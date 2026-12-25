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

package com.android.systemui.statusbar.phone;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
import static android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
import static android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
import static android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
import static android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
import static android.view.WindowManager.LayoutParams.TYPE_STATUS_BAR_ADDITIONAL;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.hardware.HardwareBuffer;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.WindowManagerGlobal;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.LinearInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.window.ScreenCaptureInternal;
import android.window.ScreenCaptureInternal.ScreenshotHardwareBuffer;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.android.systemui.shared.system.QuickStepContract;

public final class ScreenOffSuctionAnimator {

    @FunctionalInterface
    public interface SleepAction {
        void sleep(boolean animationCompleted);
    }

    private static final String TAG = "ScreenOffSuction";
    private static final ExecutorService CAPTURE_EXECUTOR =
            Executors.newSingleThreadExecutor();
    private static boolean sAnyActive;

    public static final int STYLE_SUCTION = 0;
    public static final int STYLE_BURN = 1;
    public static final int STYLE_PULSE = 2;
    public static final int STYLE_SHATTER = 3;
    public static final int STYLE_NEON = 4;
    public static final int STYLE_HALFTONE = 5;
    public static final int STYLE_FLASH = 6;
    public static final int STYLE_THERMAL = 7;
    public static final int STYLE_PEEL = 8;
    public static final int STYLE_RIPPLE = 9;
    public static final int STYLE_COLORFADE = 10;
    public static final int STYLE_CRT = 11;
    public static final int STYLE_SCALE = 12;

    private static final long DURATION_MS = 500L;
    private static final long BURN_DURATION_MS = 650L;
    private static final long PULSE_DURATION_MS = 520L;
    private static final long SHATTER_DURATION_MS = 700L;
    private static final long FLASH_DURATION_MS = 450L;
    private static final long FX_DURATION_MS = 600L;
    private static final long START_TIMEOUT_MS = 300L;
    private static final long SLEEP_TIMEOUT_MS = 1800L;
    private static final long RESTORE_DURATION_MS = 240L;

    private static final float PINCH = 0.32f;
    private static final float TWIST = 0.15f;
    private static final float STREAK = 0.03f;
    private static final float DEPTH = 0.55f;
    private static final float FEATHER_DP = 1.5f;
    private static final float CORE_BLUR_DP = 5f;
    private static final float HALO_BLUR_DP = 40f;
    private static final float CORE_INSET = 0.22f;
    private static final float END_RADIUS = 0.4f;
    private static final float EDGE_BLEND = 0.25f;
    private static final float EDGE_SOFTNESS = 0.35f;
    private static final float GRAIN_DP = 0.75f;
    private static final float GRAIN_DENSITY = 0.85f;
    private static final float GRAIN_DRIFT = 0.18f;

    private static final int LAYER_HALO = 0;
    private static final int LAYER_CORE = 1;
    private static final int LAYER_GRAIN = 2;

    private static final Interpolator COLLAPSE = new PathInterpolator(0.35f, 0.05f, 0.3f, 1f);
    private static final Interpolator PULSE_CURVE =
            new PathInterpolator(0.45f, 0.05f, 0.55f, 0.95f);

    private static final float BURN_FRONT_START = 1.28f;
    private static final float BURN_FRONT_END = -0.52f;
    private static final float PULSE_WIDTH_START = 0.02f;
    private static final float PULSE_WIDTH_GROWTH = 0.03f;
    private static final float PULSE_BEND = 0.06f;
    private static final float PULSE_CHROMA = 0.012f;
    private static final float PEEL_RADIUS = 0.08f;
    private static final int DEFAULT_ACCENT = 0xFFFF6E40;

    private static final String NOISE = ""
            + "float hash(float2 q) {\n"
            + "    float3 p3 = fract(float3(q.xyx) * 0.1031);\n"
            + "    p3 += dot(p3, p3.yzx + 33.33);\n"
            + "    return fract((p3.x + p3.y) * p3.z);\n"
            + "}\n"
            + "float vnoise(float2 q) {\n"
            + "    float2 i = floor(q);\n"
            + "    float2 f = fract(q);\n"
            + "    float2 u = f * f * (3.0 - 2.0 * f);\n"
            + "    float a = hash(i);\n"
            + "    float b = hash(i + float2(1.0, 0.0));\n"
            + "    float c = hash(i + float2(0.0, 1.0));\n"
            + "    float d = hash(i + float2(1.0, 1.0));\n"
            + "    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);\n"
            + "}\n"
            + "float fbm(float2 q) {\n"
            + "    float v = 0.0;\n"
            + "    float a = 0.5;\n"
            + "    for (int i = 0; i < 4; i++) {\n"
            + "        v += a * vnoise(q);\n"
            + "        q = q * 2.03 + float2(17.1, 9.7);\n"
            + "        a *= 0.5;\n"
            + "    }\n"
            + "    return v / 0.9375;\n"
            + "}\n";

    private static final String BURN_SHADER = ""
            + "uniform shader uContent;\n"
            + "uniform float2 uSize;\n"
            + "uniform float2 uCenter;\n"
            + "uniform float uMinDim;\n"
            + "uniform float uFront;\n"
            + "uniform float uTime;\n"
            + "layout(color) uniform half4 uAccent;\n"
            + NOISE
            + "half4 main(float2 p) {\n"
            + "    float dt = length(p - uCenter);\n"
            + "    float de = max(min(min(p.x, uSize.x - p.x), min(p.y, uSize.y - p.y)), 0.0);\n"
            + "    float base = dt / max(dt + de, 0.0001);\n"
            + "    base *= base;\n"
            + "    if (base - uFront > 0.5) {\n"
            + "        return half4(0.0, 0.0, 0.0, 1.0);\n"
            + "    }\n"
            + "    if (base - uFront < -0.27) {\n"
            + "        return half4(uContent.eval(p).rgb, 1.0);\n"
            + "    }\n"
            + "    float3 accent = float3(uAccent.rgb);\n"
            + "    float2 np = p / uMinDim;\n"
            + "    float s = base + (fbm(np * 4.0) - 0.5) * 0.24\n"
            + "            + (vnoise(np * 26.0) - 0.5) * 0.05;\n"
            + "    float e = s - uFront;\n"
            + "    float3 c;\n"
            + "    if (e < 0.0) {\n"
            + "        float heat = smoothstep(-0.12, 0.0, e);\n"
            + "        float2 src = p;\n"
            + "        if (heat > 0.0) {\n"
            + "            float2 warp = float2(vnoise(np * 18.0 + float2(0.0, uTime * 3.0)),\n"
            + "                    vnoise(np * 18.0 + float2(7.3, -uTime * 3.0))) - 0.5;\n"
            + "            src = clamp(p + warp * (0.006 * heat * uMinDim), float2(0.0), uSize);\n"
            + "        }\n"
            + "        c = float3(uContent.eval(src).rgb);\n"
            + "        c = mix(c, c * 0.55 + accent * 0.12, heat * 0.7);\n"
            + "        c *= 1.0 - 0.85 * smoothstep(-0.035, -0.004, e);\n"
            + "        c += accent * (exp(e / 0.006) * 0.9);\n"
            + "    } else {\n"
            + "        float rim = exp(-e / 0.010);\n"
            + "        float glow = exp(-e / 0.045) * 0.55;\n"
            + "        float flick = 0.65 + 0.7 * vnoise(np * 30.0 + float2(0.0, uTime * 8.0));\n"
            + "        c = accent * ((rim * 1.3 + glow) * flick);\n"
            + "        c = mix(c, float3(1.0, 0.96, 0.88),\n"
            + "                clamp(rim * flick - 0.6, 0.0, 1.0) * 0.8);\n"
            + "        float2 cg = np * 60.0;\n"
            + "        float2 cell = floor(cg);\n"
            + "        float h = hash(cell);\n"
            + "        if (h > 0.965) {\n"
            + "            float spark = smoothstep(0.38, 0.08, length(fract(cg) - 0.5));\n"
            + "            float life = 1.0 - smoothstep(0.0, 0.12 + 0.2 * hash(cell + 3.1), e);\n"
            + "            float tw = 0.6 + 0.4 * sin(uTime * 40.0 + h * 90.0);\n"
            + "            c += accent * (spark * life * tw * 1.6);\n"
            + "        }\n"
            + "    }\n"
            + "    return half4(half3(clamp(c, 0.0, 1.0)), 1.0);\n"
            + "}\n";

    private static final String PULSE_SHADER = ""
            + "uniform shader uContent;\n"
            + "uniform float2 uSize;\n"
            + "uniform float2 uCenter;\n"
            + "uniform float uRadius;\n"
            + "uniform float uWidth;\n"
            + "uniform float uBend;\n"
            + "uniform float uChroma;\n"
            + "uniform float uGlow;\n"
            + "layout(color) uniform half4 uAccent;\n"
            + "half4 main(float2 p) {\n"
            + "    float2 d = p - uCenter;\n"
            + "    float r = length(d);\n"
            + "    float x = (r - uRadius) / uWidth;\n"
            + "    if (x > 8.0) {\n"
            + "        return half4(uContent.eval(p).rgb, 1.0);\n"
            + "    }\n"
            + "    float3 accent = float3(uAccent.rgb);\n"
            + "    float tail = exp(x * 0.6) * 0.35;\n"
            + "    if (x < -8.0) {\n"
            + "        return half4(half3(clamp(accent * (tail * uGlow), 0.0, 1.0)), 1.0);\n"
            + "    }\n"
            + "    float3 c = float3(0.0);\n"
            + "    if (x > -0.3) {\n"
            + "        float2 dir = r > 0.0001 ? d / r : float2(0.0);\n"
            + "        float wave = x * exp(-x * x * 0.5);\n"
            + "        float2 src = p - dir * (uBend * wave);\n"
            + "        float2 ca = dir * (uChroma * exp(-x * x * 0.25));\n"
            + "        c.r = float(uContent.eval(clamp(src + ca, float2(0.0), uSize)).r);\n"
            + "        c.g = float(uContent.eval(clamp(src, float2(0.0), uSize)).g);\n"
            + "        c.b = float(uContent.eval(clamp(src - ca, float2(0.0), uSize)).b);\n"
            + "        c *= smoothstep(-0.3, 0.6, x);\n"
            + "    }\n"
            + "    float core = exp(-x * x * 2.0);\n"
            + "    float halo = x < 0.0 ? tail : exp(-x * 1.6) * 0.35;\n"
            + "    c += accent * ((core * 1.4 + halo) * uGlow);\n"
            + "    c = mix(c, float3(1.0), core * core * core * 0.5 * uGlow);\n"
            + "    return half4(half3(clamp(c, 0.0, 1.0)), 1.0);\n"
            + "}\n";

    private static final String FX_HEADER = ""
            + "uniform shader uContent;\n"
            + "uniform float2 uSize;\n"
            + "uniform float2 uCenter;\n"
            + "uniform float uMinDim;\n"
            + "uniform float uReach;\n"
            + "uniform float uT;\n"
            + "uniform float2 uCorner;\n"
            + "uniform float2 uDir;\n"
            + "uniform float uFront;\n"
            + "uniform float uRadius;\n"
            + "layout(color) uniform half4 uAccent;\n"
            + NOISE
            + "float3 tex(float2 q) {\n"
            + "    return float3(uContent.eval(clamp(q, float2(0.0), uSize)).rgb);\n"
            + "}\n"
            + "float luma(float3 c) {\n"
            + "    return dot(c, float3(0.2126, 0.7152, 0.0722));\n"
            + "}\n"
            + "float outward(float2 q) {\n"
            + "    return clamp(length(q - uCenter) / uReach, 0.0, 1.0);\n"
            + "}\n";

    private static final String NEON_SHADER = FX_HEADER
            + "half4 main(float2 p) {\n"
            + "    float3 c = tex(p);\n"
            + "    float lt = clamp((uT - (1.0 - outward(p)) * 0.35) / 0.65, 0.0, 1.0);\n"
            + "    if (lt <= 0.0) {\n"
            + "        return half4(half3(c), 1.0);\n"
            + "    }\n"
            + "    if (lt >= 1.0) {\n"
            + "        return half4(0.0, 0.0, 0.0, 1.0);\n"
            + "    }\n"
            + "    float3 accent = float3(uAccent.rgb);\n"
            + "    float k = max(1.5, uMinDim / 540.0);\n"
            + "    float s00 = luma(tex(p + float2(-k, -k)));\n"
            + "    float s10 = luma(tex(p + float2(0.0, -k)));\n"
            + "    float s20 = luma(tex(p + float2(k, -k)));\n"
            + "    float s01 = luma(tex(p + float2(-k, 0.0)));\n"
            + "    float s21 = luma(tex(p + float2(k, 0.0)));\n"
            + "    float s02 = luma(tex(p + float2(-k, k)));\n"
            + "    float s12 = luma(tex(p + float2(0.0, k)));\n"
            + "    float s22 = luma(tex(p + float2(k, k)));\n"
            + "    float gx = (s20 + 2.0 * s21 + s22) - (s00 + 2.0 * s01 + s02);\n"
            + "    float gy = (s02 + 2.0 * s12 + s22) - (s00 + 2.0 * s10 + s20);\n"
            + "    float edge = clamp(length(float2(gx, gy)) * 1.6, 0.0, 1.0);\n"
            + "    float fill = 1.0 - smoothstep(0.0, 0.4, lt);\n"
            + "    float glow = smoothstep(0.0, 0.25, lt) * (1.0 - smoothstep(0.55, 1.0, lt));\n"
            + "    float flick = 0.85 + 0.15 * sin(uT * 60.0 + p.y * 0.05);\n"
            + "    float3 col = c * fill + accent * (edge * glow * 1.6 * flick)\n"
            + "            + float3(edge * edge * edge * glow * 0.6);\n"
            + "    return half4(half3(min(col, float3(1.0))), 1.0);\n"
            + "}\n";

    private static final String HALFTONE_SHADER = FX_HEADER
            + "half4 main(float2 p) {\n"
            + "    float3 c = tex(p);\n"
            + "    if (uT <= 0.0) {\n"
            + "        return half4(half3(c), 1.0);\n"
            + "    }\n"
            + "    float g = max(6.0, uMinDim / 46.0);\n"
            + "    float2 q = float2(0.8660254 * p.x + 0.5 * p.y,\n"
            + "            -0.5 * p.x + 0.8660254 * p.y) / g;\n"
            + "    float2 cell = floor(q) + 0.5;\n"
            + "    float2 center = float2(0.8660254 * cell.x - 0.5 * cell.y,\n"
            + "            0.5 * cell.x + 0.8660254 * cell.y) * g;\n"
            + "    float lt = clamp((uT - (1.0 - outward(center)) * 0.4) / 0.6, 0.0, 1.0);\n"
            + "    if (lt <= 0.0) {\n"
            + "        return half4(half3(c), 1.0);\n"
            + "    }\n"
            + "    if (lt >= 1.0) {\n"
            + "        return half4(0.0, 0.0, 0.0, 1.0);\n"
            + "    }\n"
            + "    float3 cc = tex(center);\n"
            + "    float l = luma(cc);\n"
            + "    float radius = (0.15 + 0.85 * sqrt(l)) * 0.62\n"
            + "            * (1.0 - smoothstep(0.35, 1.0, lt));\n"
            + "    float aa = 1.2 / g;\n"
            + "    float dist = length(fract(q) - 0.5);\n"
            + "    float mask = 1.0 - smoothstep(radius - aa, radius + aa, dist);\n"
            + "    float3 ink = mix(cc, float3(uAccent.rgb) * (0.35 + 0.9 * l), 0.55)\n"
            + "            * (mask * (1.0 - smoothstep(0.85, 1.0, lt)));\n"
            + "    float3 col = mix(c, min(ink, float3(1.0)), smoothstep(0.0, 0.3, lt));\n"
            + "    return half4(half3(col), 1.0);\n"
            + "}\n";

    private static final String FLASH_SHADER = FX_HEADER
            + "half4 main(float2 p) {\n"
            + "    float3 c = tex(p);\n"
            + "    if (uT <= 0.0) {\n"
            + "        return half4(half3(c), 1.0);\n"
            + "    }\n"
            + "    float3 accent = float3(uAccent.rgb);\n"
            + "    float lt = clamp((uT - outward(p) * 0.3) / 0.7, 0.0, 1.0);\n"
            + "    float expo = smoothstep(0.0, 0.4, lt);\n"
            + "    float3 col = 1.0 - pow(max(1.0 - c, float3(0.0)), float3(1.0 + 7.0 * expo));\n"
            + "    col = mix(col, float3(1.0), expo * expo);\n"
            + "    col = mix(col, accent, smoothstep(0.4, 0.7, lt));\n"
            + "    float r = length(p - uCenter) / uMinDim;\n"
            + "    float pop = sin(clamp(uT / 0.6, 0.0, 1.0) * 3.14159265);\n"
            + "    col += accent * (exp(-r * 3.0) * pop * 0.5);\n"
            + "    col *= 1.0 - smoothstep(0.55, 1.0, lt);\n"
            + "    return half4(half3(min(col, float3(1.0))), 1.0);\n"
            + "}\n";

    private static final String THERMAL_SHADER = FX_HEADER
            + "float3 thermal(float h) {\n"
            + "    float3 a = mix(float3(0.0), float3(0.32, 0.0, 0.45), smoothstep(0.0, 0.2, h));\n"
            + "    a = mix(a, float3(0.85, 0.05, 0.25), smoothstep(0.2, 0.45, h));\n"
            + "    a = mix(a, float3(1.0, 0.5, 0.0), smoothstep(0.45, 0.7, h));\n"
            + "    a = mix(a, float3(1.0, 0.92, 0.3), smoothstep(0.7, 0.88, h));\n"
            + "    return mix(a, float3(1.0), smoothstep(0.88, 1.0, h));\n"
            + "}\n"
            + "half4 main(float2 p) {\n"
            + "    float3 c = tex(p);\n"
            + "    float lt = clamp((uT - (1.0 - outward(p)) * 0.3) / 0.7, 0.0, 1.0);\n"
            + "    if (lt <= 0.0) {\n"
            + "        return half4(half3(c), 1.0);\n"
            + "    }\n"
            + "    if (lt >= 1.0) {\n"
            + "        return half4(0.0, 0.0, 0.0, 1.0);\n"
            + "    }\n"
            + "    float cool = smoothstep(0.25, 1.0, lt);\n"
            + "    float2 np = p / (uMinDim * 0.02) + float2(0.0, uT * 4.0);\n"
            + "    float shimmer = (vnoise(np) - 0.5) * 0.06;\n"
            + "    float heat = max((luma(c) * 0.85 + 0.15 + shimmer) * (1.0 - cool), 0.0);\n"
            + "    return half4(half3(mix(c, thermal(heat), smoothstep(0.0, 0.3, lt))), 1.0);\n"
            + "}\n";

    private static final String PEEL_SHADER = FX_HEADER
            + "half4 main(float2 p) {\n"
            + "    float s = dot(p - uCorner, uDir);\n"
            + "    float x = s - uFront;\n"
            + "    float r = uRadius;\n"
            + "    if (x >= r) {\n"
            + "        float shadow = 1.0 - 0.45 * (1.0 - smoothstep(0.0, r * 1.5, x - r));\n"
            + "        return half4(half3(tex(p) * shadow), 1.0);\n"
            + "    }\n"
            + "    if (x <= -r) {\n"
            + "        return half4(0.0, 0.0, 0.0, 1.0);\n"
            + "    }\n"
            + "    float phi = 3.14159265 - asin(clamp(x / r, -1.0, 1.0));\n"
            + "    float u = uFront - r * phi;\n"
            + "    if (u < 0.0) {\n"
            + "        return half4(half3(x > 0.0 ? tex(p) * 0.55 : float3(0.0)), 1.0);\n"
            + "    }\n"
            + "    float3 c = tex(p + (u - s) * uDir);\n"
            + "    float shade = 0.35 + 0.65 * (-cos(phi));\n"
            + "    c = c * shade * 0.9 + float3(uAccent.rgb) * (0.1 * shade);\n"
            + "    return half4(half3(min(c, float3(1.0))), 1.0);\n"
            + "}\n";

    private static final String RIPPLE_SHADER = FX_HEADER
            + "half4 main(float2 p) {\n"
            + "    float2 dv = p - uCenter;\n"
            + "    float r = length(dv);\n"
            + "    float rn = r / uReach;\n"
            + "    float front = uT * 1.6;\n"
            + "    if (rn >= front) {\n"
            + "        return half4(half3(tex(p)), 1.0);\n"
            + "    }\n"
            + "    float k = front - rn;\n"
            + "    float sink = 1.0 - smoothstep(0.0, 0.5, k);\n"
            + "    if (sink <= 0.0) {\n"
            + "        return half4(0.0, 0.0, 0.0, 1.0);\n"
            + "    }\n"
            + "    float2 dir = r > 0.0001 ? dv / r : float2(0.0);\n"
            + "    float amp = uMinDim * 0.018 * exp(-k * 2.5) * smoothstep(0.0, 0.04, k);\n"
            + "    float ph = rn * 46.0 - uT * 30.0;\n"
            + "    float3 c = tex(p + dir * (sin(ph) * amp));\n"
            + "    float spec = pow(max(cos(ph), 0.0), 6.0) * exp(-k * 3.0) * 0.35\n"
            + "            * smoothstep(0.0, 0.04, k);\n"
            + "    c = (c + mix(float3(1.0), float3(uAccent.rgb), 0.5) * spec) * sink;\n"
            + "    return half4(half3(min(c, float3(1.0))), 1.0);\n"
            + "}\n";

    private static final String SHATTER_SHADER = FX_HEADER
            + "float2 vert(float2 v, float g) {\n"
            + "    return (v + (float2(hash(v), hash(v + 41.7)) - 0.5) * 0.6) * g;\n"
            + "}\n"
            + "half4 main(float2 p) {\n"
            + "    float g = uMinDim / 6.0;\n"
            + "    float2 home = floor(p / g);\n"
            + "    float3 accent = float3(uAccent.rgb);\n"
            + "    for (int j = 0; j < 3; j++) {\n"
            + "        for (int i = 0; i < 3; i++) {\n"
            + "            float2 cell = home + float2(i == 0 ? 0.0 : (i == 1 ? -1.0 : 1.0),\n"
            + "                    j == 0 ? 0.0 : (j == 1 ? -1.0 : 1.0));\n"
            + "            float2 v00 = vert(cell, g);\n"
            + "            float2 v10 = vert(cell + float2(1.0, 0.0), g);\n"
            + "            float2 v11 = vert(cell + float2(1.0, 1.0), g);\n"
            + "            float2 v01 = vert(cell + float2(0.0, 1.0), g);\n"
            + "            bool flip = hash(cell + 7.3) < 0.5;\n"
            + "            for (int k = 0; k < 2; k++) {\n"
            + "                float2 a = k == 0 ? v00 : (flip ? v00 : v10);\n"
            + "                float2 b = k == 0 ? v10 : v11;\n"
            + "                float2 c = k == 0 ? (flip ? v11 : v01) : v01;\n"
            + "                float2 m = (a + b + c) / 3.0;\n"
            + "                float r0 = hash(cell * 1.37 + float(k) * 3.1);\n"
            + "                float r1 = hash(cell * 2.11 + float(k) * 5.7);\n"
            + "                float d = outward(m);\n"
            + "                float lp = (uT - (0.12 + d * 0.38 + r0 * 0.1)) / 0.4;\n"
            + "                lp = clamp(lp, 0.0, 1.0);\n"
            + "                float2 src = p;\n"
            + "                if (lp > 0.0) {\n"
            + "                    float ang = (r1 - 0.5) * 3.0 * lp * lp;\n"
            + "                    float scale = 1.0 - 0.55 * lp;\n"
            + "                    float2 away = m - uCenter;\n"
            + "                    float al = length(away);\n"
            + "                    float2 push = al > 0.001 ? away / al : float2(0.0);\n"
            + "                    float2 off = push * (g * (0.15 + 0.35 * r1) * lp);\n"
            + "                    float2 q = (p - m - off) / scale;\n"
            + "                    float ca = cos(ang);\n"
            + "                    float sa = sin(ang);\n"
            + "                    src = m + float2(q.x * ca + q.y * sa, -q.x * sa + q.y * ca);\n"
            + "                }\n"
            + "                float2 e0 = b - a;\n"
            + "                float2 e1 = c - a;\n"
            + "                float2 e2 = src - a;\n"
            + "                float den = e0.x * e1.y - e1.x * e0.y;\n"
            + "                float wb = (e2.x * e1.y - e1.x * e2.y) / den;\n"
            + "                float wc = (e0.x * e2.y - e2.x * e0.y) / den;\n"
            + "                float wa = 1.0 - wb - wc;\n"
            + "                if (min(wa, min(wb, wc)) >= -0.0001) {\n"
            + "                    float3 col = tex(src) * ((1.0 - lp) * (1.0 - 0.25 * lp));\n"
            + "                    float crack = smoothstep(d * 0.35, d * 0.35 + 0.1, uT)\n"
            + "                            * (1.0 - lp);\n"
            + "                    if (crack > 0.0) {\n"
            + "                        float area = abs(den);\n"
            + "                        float ea = wa * area / max(length(c - b), 0.001);\n"
            + "                        float eb = wb * area / max(length(a - c), 0.001);\n"
            + "                        float ec = wc * area / max(length(b - a), 0.001);\n"
            + "                        float ed = min(ea, min(eb, ec));\n"
            + "                        float line = (1.0 - smoothstep(0.6, 1.8, ed)) * crack;\n"
            + "                        float glint = (1.0 - smoothstep(1.8, 6.0, ed))\n"
            + "                                * crack * 0.25;\n"
            + "                        col += float3(line * 0.85) + accent * glint;\n"
            + "                    }\n"
            + "                    return half4(half3(min(col, float3(1.0))), 1.0);\n"
            + "                }\n"
            + "            }\n"
            + "        }\n"
            + "    }\n"
            + "    return half4(0.0, 0.0, 0.0, 1.0);\n"
            + "}\n";

    private static final String COLORFADE_SHADER = FX_HEADER
            + "half4 main(float2 p) {\n"
            + "    float3 c = tex(p);\n"
            + "    float fade = 1.0 - smoothstep(0.0, 1.0, uT);\n"
            + "    float lum = luma(c);\n"
            + "    c = mix(float3(lum), c, mix(0.25, 1.0, fade));\n"
            + "    return half4(half3(c * (fade * fade)), 1.0);\n"
            + "}\n";

    private static final String CRT_SHADER = FX_HEADER
            + "float scurve(float v, float s) {\n"
            + "    float x = v - 0.5;\n"
            + "    float k = 1.0 / (1.0 + exp(-s * 0.5));\n"
            + "    float y = 1.0 / (1.0 + exp(-s * x));\n"
            + "    return clamp((y - (1.0 - k)) / (2.0 * k - 1.0), 0.0, 1.0);\n"
            + "}\n"
            + "half4 main(float2 p) {\n"
            + "    float2 h = uSize * 0.5;\n"
            + "    if (uT < 0.5) {\n"
            + "        float st = uT * 2.0;\n"
            + "        float ar = max(0.004, 1.0 - scurve(st, 7.5));\n"
            + "        float ag = max(0.004, 1.0 - scurve(st, 8.0));\n"
            + "        float ab = max(0.004, 1.0 - scurve(st, 8.5));\n"
            + "        float dy = p.y - h.y;\n"
            + "        float yr = h.y + dy / ar;\n"
            + "        float yg = h.y + dy / ag;\n"
            + "        float yb = h.y + dy / ab;\n"
            + "        float3 c = float3(0.0);\n"
            + "        if (yr >= 0.0 && yr <= uSize.y) c.r = tex(float2(p.x, yr)).r;\n"
            + "        if (yg >= 0.0 && yg <= uSize.y) c.g = tex(float2(p.x, yg)).g;\n"
            + "        if (yb >= 0.0 && yb <= uSize.y) c.b = tex(float2(p.x, yb)).b;\n"
            + "        if (yg >= 0.0 && yg <= uSize.y) {\n"
            + "            c += float3(1.0 - ag);\n"
            + "        }\n"
            + "        return half4(half3(clamp(c, 0.0, 1.0)), 1.0);\n"
            + "    }\n"
            + "    float st = (uT - 0.5) * 2.0;\n"
            + "    float ag = scurve(st, 8.0);\n"
            + "    float halfW = h.x * max(0.0, 1.0 - ag);\n"
            + "    float halfH = max(1.5, uMinDim * 0.004 * (1.0 - 0.6 * ag));\n"
            + "    if (abs(p.x - h.x) <= halfW && abs(p.y - h.y) <= halfH) {\n"
            + "        float b = (1.0 - ag * 0.75) * (1.0 - smoothstep(0.8, 1.0, st));\n"
            + "        return half4(half3(float3(b)), 1.0);\n"
            + "    }\n"
            + "    return half4(0.0, 0.0, 0.0, 1.0);\n"
            + "}\n";

    private static final String SCALE_SHADER = FX_HEADER
            + "float scurve(float v, float s) {\n"
            + "    float x = v - 0.5;\n"
            + "    float k = 1.0 / (1.0 + exp(-s * 0.5));\n"
            + "    float y = 1.0 / (1.0 + exp(-s * x));\n"
            + "    return clamp((y - (1.0 - k)) / (2.0 * k - 1.0), 0.0, 1.0);\n"
            + "}\n"
            + "half4 main(float2 p) {\n"
            + "    float s = 1.0 - scurve(uT, 8.0);\n"
            + "    if (s <= 0.002) {\n"
            + "        return half4(0.0, 0.0, 0.0, 1.0);\n"
            + "    }\n"
            + "    float2 h = uSize * 0.5;\n"
            + "    float2 src = h + (p - h) / s;\n"
            + "    if (src.x < 0.0 || src.x > uSize.x || src.y < 0.0 || src.y > uSize.y) {\n"
            + "        return half4(0.0, 0.0, 0.0, 1.0);\n"
            + "    }\n"
            + "    return half4(half3(tex(src) * s), 1.0);\n"
            + "}\n";

    private static final String SHADER = ""
            + "uniform shader uContent;\n"
            + "uniform float2 uSize;\n"
            + "uniform float2 uCenter;\n"
            + "uniform float uReach;\n"
            + "uniform float uCollapse;\n"
            + "uniform float uPinch;\n"
            + "uniform float uTwist;\n"
            + "uniform float uStreak;\n"
            + "uniform float uFade;\n"
            + "uniform float uDepth;\n"
            + "uniform float uFeather;\n"
            + "uniform float uRound;\n"
            + "uniform float uRadius;\n"
            + "uniform float uBlend;\n"
            + "uniform float uSoft;\n"
            + "uniform float uInset;\n"
            + "uniform float uLayer;\n"
            + "uniform float uGrain;\n"
            + "uniform float uGrainSize;\n"
            + "uniform float uGrainDensity;\n"
            + "uniform float uTime;\n"
            + "uniform float uDrift;\n"
            + "float hash(float2 q) {\n"
            + "    float3 p3 = fract(float3(q.xyx) * 0.1031);\n"
            + "    p3 += dot(p3, p3.yzx + 33.33);\n"
            + "    return fract((p3.x + p3.y) * p3.z);\n"
            + "}\n"
            + "float coverage(float2 q, float feather) {\n"
            + "    float2 h = uSize * 0.5;\n"
            + "    float2 k = abs(q - h) - (h - uRound);\n"
            + "    float sdr = length(max(k, 0.0)) + min(max(k.x, k.y), 0.0) - uRound;\n"
            + "    float sdc = length(q - h) - uRadius;\n"
            + "    float m = clamp(0.5 + 0.5 * (sdc - sdr) / uBlend, 0.0, 1.0);\n"
            + "    float sd = mix(sdr, sdc, m) + uBlend * m * (1.0 - m) + uInset;\n"
            + "    return smoothstep(0.0, 1.0, clamp(-sd / feather, 0.0, 1.0));\n"
            + "}\n"
            + "float4 tap(float2 q, float feather) {\n"
            + "    float c = coverage(q, feather);\n"
            + "    return float4(float4(uContent.eval(q)).rgb * c, c);\n"
            + "}\n"
            + "half4 main(float2 p) {\n"
            + "    float s = max(1.0 - uCollapse, 0.0005);\n"
            + "    float2 d = p - uCenter;\n"
            + "    float r = length(d);\n"
            + "    float v = r / (uReach * s);\n"
            + "    float w = clamp(1.0 - v, 0.0, 1.0);\n"
            + "    float rs = v * (1.0 + uPinch * w * w);\n"
            + "    float a = uTwist * w * w;\n"
            + "    float ca = cos(a);\n"
            + "    float sa = sin(a);\n"
            + "    float2 dir = r > 0.0001 ? d / r : float2(0.0);\n"
            + "    dir = float2(dir.x * ca - dir.y * sa, dir.x * sa + dir.y * ca);\n"
            + "    float2 src = uCenter + dir * (rs * uReach);\n"
            + "    float feather = max(uFeather / s, uSoft + 0.001);\n"
            + "    float shade = 1.0 - uDepth * exp(-3.0 * v);\n"
            + "    if (uLayer > 1.5) {\n"
            + "        if (uGrain < 0.001) {\n"
            + "            return half4(0.0);\n"
            + "        }\n"
            + "        float4 c = tap(src, feather);\n"
            + "        float band = smoothstep(0.0, 0.2, c.a)\n"
            + "                * (1.0 - smoothstep(0.6, 1.0, c.a));\n"
            + "        float2 nrm = r > 0.0001 ? d / r : float2(0.0);\n"
            + "        float den = band * uGrainDensity * 0.65;\n"
            + "        float2 cell = floor((p + nrm * uDrift) / uGrainSize);\n"
            + "        float th = 0.1 + 0.9 * hash(cell);\n"
            + "        float2 cell2 = floor((p + nrm * (uDrift * 0.6)) / uGrainSize) + 41.0;\n"
            + "        float th2 = 0.1 + 0.9 * hash(cell2);\n"
            + "        float vis = max(smoothstep(th - 0.06, th + 0.06, den),\n"
            + "                smoothstep(th2 - 0.06, th2 + 0.06, den));\n"
            + "        float k = vis * uGrain * uFade;\n"
            + "        float glint = 0.85 + 0.3 * (0.5 + 0.5 * sin(uTime * 9.0\n"
            + "                + hash(cell + 17.0) * 6.2831));\n"
            + "        float3 base = c.rgb / max(c.a, 0.0001);\n"
            + "        float3 grain = clamp(base * (1.15 * glint) + 0.08, 0.0, 1.0) * shade;\n"
            + "        return half4(half3(grain * k), half(k));\n"
            + "    }\n"
            + "    float4 col;\n"
            + "    if (uStreak < 0.5) {\n"
            + "        col = tap(src, feather);\n"
            + "    } else {\n"
            + "        float4 acc = float4(0.0);\n"
            + "        float total = 0.0;\n"
            + "        for (int i = 0; i < 6; i++) {\n"
            + "            float f = float(i) / 5.0;\n"
            + "            float wt = 1.0 - 0.7 * f;\n"
            + "            acc += tap(src + dir * (f * uStreak), feather) * wt;\n"
            + "            total += wt;\n"
            + "        }\n"
            + "        col = acc / total;\n"
            + "    }\n"
            + "    float3 rgb = col.rgb * (shade * uFade);\n"
            + "    return half4(half3(rgb), half(col.a * uFade));\n"
            + "}\n";

    private final Context mContext;
    private final float mDensity;
    private final float mPeakVelocity;
    private final Handler mHandler = new Handler(Looper.getMainLooper());

    private Context mWindowContext;
    private WindowManager mWindowManager;
    private OverlayRoot mView;
    private boolean mViewAdded;
    private HardwareBuffer mBuffer;
    private Bitmap mBitmap;
    private ValueAnimator mAnimator;
    private View mNavRoot;
    private float mNavAlpha = 1f;
    private boolean mNavHidden;
    private SleepAction mSleepAction;
    private int mStyle = STYLE_SUCTION;
    private static final float CAPTURE_SCALE = 0.5f;
    private static final float BLUR_UPDATE_STEP_PX = 1.5f;
    private boolean mActive;
    private boolean mListening;
    private int mDisplayId = Display.INVALID_DISPLAY;
    private int mGeneration;
    private final RuntimeShader[] mSuctionShaders = new RuntimeShader[3];
    @Nullable private RuntimeShader mEffectShader;
    private int mEffectShaderStyle = -1;

    private final Runnable mSleepTimeout = this::restore;
    private final Runnable mStartTimeout = this::sleepNow;

    private final DisplayManager.DisplayListener mDisplayListener =
            new DisplayManager.DisplayListener() {
                @Override
                public void onDisplayAdded(int displayId) { }

                @Override
                public void onDisplayRemoved(int displayId) {
                    if (displayId == mDisplayId) {
                        mSleepAction = null;
                        teardown();
                    }
                }

                @Override
                public void onDisplayChanged(int displayId) {
                    if (displayId == mDisplayId && isDisplayAsleep()) {
                        mSleepAction = null;
                        teardown();
                    }
                }
            };

    public ScreenOffSuctionAnimator(@NonNull Context context) {
        mContext = context;
        mDensity = context.getResources().getDisplayMetrics().density;
        float peak = 0f;
        for (int i = 0; i <= 100; i++) {
            peak = Math.max(peak, velocity(i / 100f));
        }
        mPeakVelocity = Math.max(peak, 0.0001f);
    }

    public void prepare(int style) {
        ensureWindowManager();
        if (style == STYLE_SUCTION) {
            for (int i = 0; i < mSuctionShaders.length; i++) {
                getSuctionShader(i);
            }
        } else {
            getEffectShader(style);
        }
    }

    private void ensureWindowManager() {
        if (mWindowManager == null) {
            mWindowContext = mContext.createWindowContext(TYPE_STATUS_BAR_ADDITIONAL, null);
            mWindowManager = mWindowContext.getSystemService(WindowManager.class);
        }
    }

    private RuntimeShader getSuctionShader(int layer) {
        RuntimeShader shader = mSuctionShaders[layer];
        if (shader == null) {
            shader = new RuntimeShader(SHADER);
            mSuctionShaders[layer] = shader;
        }
        return shader;
    }

    private RuntimeShader getEffectShader(int style) {
        if (mEffectShader == null || mEffectShaderStyle != style) {
            mEffectShader = new RuntimeShader(shaderFor(style));
            mEffectShaderStyle = style;
        }
        return mEffectShader;
    }

    public boolean isRunning() {
        return mActive;
    }

    public static boolean isAnyRunning() {
        return sAnyActive;
    }

    public static int styleFromPref(@Nullable String value) {
        if (value == null) {
            return STYLE_SUCTION;
        }
        switch (value) {
            case "burn":
                return STYLE_BURN;
            case "pulse":
                return STYLE_PULSE;
            case "shatter":
                return STYLE_SHATTER;
            case "neon":
                return STYLE_NEON;
            case "halftone":
                return STYLE_HALFTONE;
            case "flash":
                return STYLE_FLASH;
            case "thermal":
                return STYLE_THERMAL;
            case "peel":
                return STYLE_PEEL;
            case "ripple":
                return STYLE_RIPPLE;
            case "colorfade":
                return STYLE_COLORFADE;
            case "crt":
                return STYLE_CRT;
            case "scale":
                return STYLE_SCALE;
            default:
                return STYLE_SUCTION;
        }
    }

    public boolean start(float rawX, float rawY, @Nullable View navRoot, int style,
            @NonNull SleepAction sleepAction) {
        if (mActive || sAnyActive || !ValueAnimator.areAnimatorsEnabled()) {
            return false;
        }
        final Display display = mContext.getDisplay();
        if (display == null || display.getState() != Display.STATE_ON) {
            return false;
        }
        mActive = true;
        sAnyActive = true;
        mStyle = style;
        mDisplayId = display.getDisplayId();
        mSleepAction = sleepAction;
        mNavRoot = navRoot;
        final int generation = ++mGeneration;
        final int displayId = mDisplayId;
        registerDisplayListener();
        CAPTURE_EXECUTOR.execute(() -> {
            final ScreenshotHardwareBuffer shot = capture(displayId);
            mHandler.post(() -> onCaptured(generation, shot, rawX, rawY));
        });
        return true;
    }

    public void destroy() {
        mSleepAction = null;
        teardown();
        mWindowManager = null;
        mWindowContext = null;
    }

    @Nullable
    private static ScreenshotHardwareBuffer capture(int displayId) {
        try {
            final ScreenCaptureInternal.SynchronousScreenCaptureListener listener =
                    ScreenCaptureInternal.createSyncCaptureListener();
            final ScreenCaptureInternal.CaptureArgs captureArgs =
                    new ScreenCaptureInternal.CaptureArgs.Builder<>()
                            .setFrameScale(CAPTURE_SCALE)
                            .build();
            WindowManagerGlobal.getWindowManagerService()
                    .captureDisplay(displayId, captureArgs, listener);
            return listener.getBuffer();
        } catch (Exception e) {
            Log.w(TAG, "Unable to capture display " + displayId, e);
            return null;
        }
    }

    private void onCaptured(int generation, @Nullable ScreenshotHardwareBuffer shot,
            float rawX, float rawY) {
        if (generation != mGeneration || !mActive) {
            if (shot != null) {
                shot.getHardwareBuffer().close();
            }
            return;
        }
        final Bitmap bitmap = shot != null ? shot.asBitmap() : null;
        if (bitmap == null) {
            if (shot != null) {
                shot.getHardwareBuffer().close();
            }
            sleepNow();
            return;
        }
        mBuffer = shot.getHardwareBuffer();
        mBitmap = bitmap;
        try {
            attachOverlay(generation, bitmap, rawX, rawY);
        } catch (RuntimeException e) {
            Log.w(TAG, "Unable to show screen-off overlay", e);
            sleepNow();
        }
    }

    private void attachOverlay(int generation, Bitmap bitmap, float rawX, float rawY) {
        ensureWindowManager();
        final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                MATCH_PARENT, MATCH_PARENT, TYPE_STATUS_BAR_ADDITIONAL,
                FLAG_NOT_FOCUSABLE | FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS
                        | FLAG_HARDWARE_ACCELERATED,
                PixelFormat.OPAQUE);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.setTitle(TAG);
        lp.setFitInsetsTypes(0);
        lp.layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        lp.windowAnimations = 0;
        final ColorSpace colorSpace = bitmap.getColorSpace();
        if (colorSpace != null && colorSpace.isWideGamut()) {
            lp.setColorMode(ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT);
        }
        mView = new OverlayRoot(mWindowContext, generation, bitmap, rawX, rawY, mStyle);
        mWindowManager.addView(mView, lp);
        mViewAdded = true;
        mHandler.postDelayed(mStartTimeout, START_TIMEOUT_MS);
    }

    private void onOverlayShown(int generation) {
        if (generation != mGeneration || mView == null || mAnimator != null) {
            return;
        }
        mHandler.removeCallbacks(mStartTimeout);
        if (mNavRoot != null && mNavRoot.isAttachedToWindow()) {
            mNavAlpha = mNavRoot.getAlpha();
            mNavRoot.setAlpha(0f);
            mNavHidden = true;
        }
        mAnimator = ValueAnimator.ofFloat(0f, 1f);
        mAnimator.setDuration(durationFor(mStyle));
        mAnimator.setInterpolator(new LinearInterpolator());
        mAnimator.addUpdateListener(a -> {
            if (mView != null) {
                mView.setProgress(a.getAnimatedFraction());
            }
        });
        mAnimator.addListener(new AnimatorListenerAdapter() {
            private boolean mCancelled;

            @Override
            public void onAnimationCancel(Animator animation) {
                mCancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (!mCancelled && generation == mGeneration) {
                    requestSleep();
                }
            }
        });
        mAnimator.start();
    }

    private void requestSleep() {
        mAnimator = null;
        final SleepAction action = mSleepAction;
        mSleepAction = null;
        if (action == null) {
            return;
        }
        mHandler.removeCallbacks(mSleepTimeout);
        mHandler.postDelayed(mSleepTimeout, SLEEP_TIMEOUT_MS);
        action.sleep(true);
    }

    private void sleepNow() {
        final SleepAction action = mSleepAction;
        mSleepAction = null;
        teardown();
        if (action != null) {
            action.sleep(false);
        }
    }

    private void restore() {
        if (mView == null) {
            teardown();
            return;
        }
        final int generation = mGeneration;
        mView.animate()
                .alpha(0f)
                .setDuration(RESTORE_DURATION_MS)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    if (generation == mGeneration) {
                        teardown();
                    }
                })
                .start();
        if (mNavHidden && mNavRoot != null) {
            mNavRoot.animate().alpha(mNavAlpha).setDuration(RESTORE_DURATION_MS).start();
            mNavHidden = false;
        }
    }

    private void teardown() {
        mGeneration++;
        mHandler.removeCallbacks(mStartTimeout);
        mHandler.removeCallbacks(mSleepTimeout);
        unregisterDisplayListener();
        if (mAnimator != null) {
            final ValueAnimator animator = mAnimator;
            mAnimator = null;
            animator.cancel();
        }
        if (mView != null) {
            mView.animate().cancel();
            if (mViewAdded && mWindowManager != null) {
                try {
                    mWindowManager.removeViewImmediate(mView);
                } catch (IllegalArgumentException e) {
                    Log.w(TAG, "Overlay already removed", e);
                }
            }
            mViewAdded = false;
            mView = null;
        }
        if (mNavRoot != null && mNavHidden) {
            mNavRoot.setAlpha(mNavAlpha);
        }
        mNavHidden = false;
        mNavRoot = null;
        if (mBitmap != null) {
            mBitmap.recycle();
            mBitmap = null;
        }
        if (mBuffer != null) {
            mBuffer.close();
            mBuffer = null;
        }
        if (mActive) {
            sAnyActive = false;
        }
        mActive = false;
    }

    private void registerDisplayListener() {
        if (mListening) {
            return;
        }
        final DisplayManager dm = mContext.getSystemService(DisplayManager.class);
        if (dm == null) {
            return;
        }
        dm.registerDisplayListener(mDisplayListener, mHandler,
                DisplayManager.EVENT_TYPE_DISPLAY_CHANGED
                        | DisplayManager.EVENT_TYPE_DISPLAY_STATE
                        | DisplayManager.EVENT_TYPE_DISPLAY_REMOVED);
        mListening = true;
    }

    private void unregisterDisplayListener() {
        if (!mListening) {
            return;
        }
        final DisplayManager dm = mContext.getSystemService(DisplayManager.class);
        if (dm != null) {
            dm.unregisterDisplayListener(mDisplayListener);
        }
        mListening = false;
    }

    private boolean isDisplayAsleep() {
        final DisplayManager dm = mContext.getSystemService(DisplayManager.class);
        final Display display = dm != null ? dm.getDisplay(mDisplayId) : null;
        if (display == null) {
            return true;
        }
        final int state = display.getState();
        return state == Display.STATE_OFF
                || state == Display.STATE_DOZE
                || state == Display.STATE_DOZE_SUSPEND;
    }

    private static long durationFor(int style) {
        switch (style) {
            case STYLE_BURN:
                return BURN_DURATION_MS;
            case STYLE_PULSE:
                return PULSE_DURATION_MS;
            case STYLE_SHATTER:
                return SHATTER_DURATION_MS;
            case STYLE_FLASH:
            case STYLE_COLORFADE:
            case STYLE_SCALE:
                return FLASH_DURATION_MS;
            case STYLE_CRT:
                return DURATION_MS;
            case STYLE_NEON:
            case STYLE_HALFTONE:
            case STYLE_THERMAL:
            case STYLE_PEEL:
            case STYLE_RIPPLE:
                return FX_DURATION_MS;
            default:
                return DURATION_MS;
        }
    }

    private static String shaderFor(int style) {
        switch (style) {
            case STYLE_BURN:
                return BURN_SHADER;
            case STYLE_PULSE:
                return PULSE_SHADER;
            case STYLE_SHATTER:
                return SHATTER_SHADER;
            case STYLE_NEON:
                return NEON_SHADER;
            case STYLE_HALFTONE:
                return HALFTONE_SHADER;
            case STYLE_FLASH:
                return FLASH_SHADER;
            case STYLE_THERMAL:
                return THERMAL_SHADER;
            case STYLE_PEEL:
                return PEEL_SHADER;
            case STYLE_COLORFADE:
                return COLORFADE_SHADER;
            case STYLE_CRT:
                return CRT_SHADER;
            case STYLE_SCALE:
                return SCALE_SHADER;
            default:
                return RIPPLE_SHADER;
        }
    }

    private int resolveAccent() {
        try {
            return mContext.getColor(android.R.color.system_accent1_500) | 0xFF000000;
        } catch (RuntimeException e) {
            return DEFAULT_ACCENT;
        }
    }

    private static float velocity(float t) {
        final float h = 0.01f;
        final float a = Math.max(t - h, 0f);
        final float b = Math.min(t + h, 1f);
        return (COLLAPSE.getInterpolation(b) - COLLAPSE.getInterpolation(a)) / (b - a);
    }

    private static float farthest(float x, float y, float w, float h) {
        return Math.max(Math.max((float) Math.hypot(x, y), (float) Math.hypot(w - x, y)),
                Math.max((float) Math.hypot(x, h - y), (float) Math.hypot(w - x, h - y)));
    }

    private static float smootherstep(float edge0, float edge1, float x) {
        final float t = Math.max(0f, Math.min(1f, (x - edge0) / (edge1 - edge0)));
        return t * t * t * (t * (t * 6f - 15f) + 10f);
    }

    private final class OverlayRoot extends FrameLayout {

        private final int mToken;
        @Nullable private final SuctionView mHalo;
        @Nullable private final SuctionView mCore;
        @Nullable private final SuctionView mGrain;
        @Nullable private final EffectView mEffect;

        OverlayRoot(Context context, int token, Bitmap content, float rawX, float rawY,
                int style) {
            super(context);
            mToken = token;
            setBackgroundColor(Color.BLACK);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            if (style != STYLE_SUCTION) {
                mHalo = null;
                mCore = null;
                mGrain = null;
                mEffect = new EffectView(context, content, rawX, rawY, style, resolveAccent());
                addView(mEffect, new LayoutParams(MATCH_PARENT, MATCH_PARENT));
                return;
            }
            mEffect = null;
            mHalo = new SuctionView(context, content, rawX, rawY, LAYER_HALO);
            mCore = new SuctionView(context, content, rawX, rawY, LAYER_CORE);
            mGrain = new SuctionView(context, content, rawX, rawY, LAYER_GRAIN);
            addView(mHalo, new LayoutParams(MATCH_PARENT, MATCH_PARENT));
            addView(mCore, new LayoutParams(MATCH_PARENT, MATCH_PARENT));
            addView(mGrain, new LayoutParams(MATCH_PARENT, MATCH_PARENT));
        }

        void setProgress(float progress) {
            if (mEffect != null) {
                mEffect.setProgress(progress);
                return;
            }
            mHalo.setProgress(progress);
            mCore.setProgress(progress);
            mGrain.setProgress(progress);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            getViewTreeObserver().registerFrameCommitCallback(() -> onOverlayShown(mToken));
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (oldw > 0 && oldh > 0 && (w != oldw || h != oldh)) {
                post(ScreenOffSuctionAnimator.this::sleepNow);
            }
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent event) {
            return true;
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public boolean onTouchEvent(MotionEvent event) {
            return true;
        }
    }

    private final class SuctionView extends View {

        private final Bitmap mContent;
        private final float mRawX;
        private final float mRawY;
        private final int mLayer;
        private final RuntimeShader mShader;
        private final BitmapShader mBitmapShader;
        private final Paint mPaint = new Paint();
        private final Matrix mMatrix = new Matrix();
        private final int[] mLocation = new int[2];
        private final float mCorner;

        private float mProgress;
        private float mBlur;

        SuctionView(Context context, Bitmap content, float rawX, float rawY, int layer) {
            super(context);
            mContent = content;
            mRawX = rawX;
            mRawY = rawY;
            mLayer = layer;
            mShader = getSuctionShader(layer);
            mCorner = QuickStepContract.getWindowCornerRadius(context);
            mBitmapShader = new BitmapShader(content, Shader.TileMode.CLAMP,
                    Shader.TileMode.CLAMP);
            mBitmapShader.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
            mPaint.setShader(mShader);
        }

        void setProgress(float progress) {
            mProgress = progress;
            final float blur;
            if (mLayer == LAYER_HALO) {
                blur = HALO_BLUR_DP * mDensity * smootherstep(0.05f, 0.85f, progress);
            } else if (mLayer == LAYER_CORE) {
                blur = CORE_BLUR_DP * mDensity * smootherstep(0.18f, 0.85f, progress);
            } else {
                blur = 0f;
            }
            if (Math.abs(blur - mBlur) >= BLUR_UPDATE_STEP_PX || (blur < 0.5f && mBlur >= 0.5f)) {
                mBlur = blur;
                setRenderEffect(blur < 0.5f ? null
                        : RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.DECAL));
            }
            invalidate();
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            final int w = getWidth();
            final int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            mMatrix.setScale((float) w / mContent.getWidth(), (float) h / mContent.getHeight());
            mBitmapShader.setLocalMatrix(mMatrix);
            mShader.setInputShader("uContent", mBitmapShader);

            getLocationOnScreen(mLocation);
            final float cx = Math.max(0f, Math.min(w, mRawX - mLocation[0]));
            final float cy = Math.max(0f, Math.min(h, mRawY - mLocation[1]));
            final float reach = Math.max(1f, Math.max(
                    Math.max((float) Math.hypot(cx, cy), (float) Math.hypot(w - cx, cy)),
                    Math.max((float) Math.hypot(cx, h - cy), (float) Math.hypot(w - cx, h - cy))));

            final float t = mProgress;
            final float collapse = COLLAPSE.getInterpolation(t);
            final float speed = velocity(t) / mPeakVelocity;
            final float minDim = Math.min(w, h);
            final float halfDiagonal = (float) Math.hypot(w, h) * 0.5f + 2f;
            final float corner = Math.min(mCorner, minDim * 0.5f);
            final float edge = smootherstep(0.03f, 0.6f, t);

            mShader.setFloatUniform("uSize", w, h);
            mShader.setFloatUniform("uCenter", cx, cy);
            mShader.setFloatUniform("uReach", reach);
            mShader.setFloatUniform("uCollapse", collapse);
            mShader.setFloatUniform("uPinch", PINCH * smootherstep(0f, 0.6f, t));
            mShader.setFloatUniform("uTwist", TWIST * collapse * collapse);
            final boolean core = mLayer == LAYER_CORE;
            mShader.setFloatUniform("uStreak", core && t > 0f ? STREAK * minDim * speed : 0f);
            mShader.setFloatUniform("uFade",
                    (float) Math.sqrt(smootherstep(0f, 1f, 1f - collapse)));
            mShader.setFloatUniform("uDepth", DEPTH * collapse);
            mShader.setFloatUniform("uFeather", 0.001f
                    + FEATHER_DP * mDensity * smootherstep(0f, 0.1f, collapse)
                    * (1f + 4f * collapse));
            mShader.setFloatUniform("uRound",
                    corner + (minDim * 0.5f - corner) * smootherstep(0.05f, 0.6f, t));
            mShader.setFloatUniform("uRadius", halfDiagonal
                    + (END_RADIUS * minDim - halfDiagonal) * smootherstep(0f, 0.6f, t));
            mShader.setFloatUniform("uBlend", 1f + EDGE_BLEND * minDim * smootherstep(0f, 0.5f, t));
            mShader.setFloatUniform("uSoft", EDGE_SOFTNESS * minDim * edge);
            mShader.setFloatUniform("uInset", core ? CORE_INSET * minDim * edge : 0f);
            mShader.setFloatUniform("uLayer", mLayer);
            mShader.setFloatUniform("uGrain", mLayer == LAYER_GRAIN ? edge : 0f);
            mShader.setFloatUniform("uGrainSize", Math.max(1f, Math.round(GRAIN_DP * mDensity)));
            mShader.setFloatUniform("uGrainDensity", GRAIN_DENSITY);
            mShader.setFloatUniform("uTime", t * DURATION_MS / 1000f);
            mShader.setFloatUniform("uDrift", GRAIN_DRIFT * minDim * collapse);
            canvas.drawPaint(mPaint);
        }
    }

    private final class EffectView extends View {

        private final Bitmap mContent;
        private final float mRawX;
        private final float mRawY;
        private final int mStyle;
        private final RuntimeShader mShader;
        private final BitmapShader mBitmapShader;
        private final Paint mPaint = new Paint();
        private final Matrix mMatrix = new Matrix();
        private final int[] mLocation = new int[2];

        private float mProgress;

        EffectView(Context context, Bitmap content, float rawX, float rawY, int style,
                int accent) {
            super(context);
            mContent = content;
            mRawX = rawX;
            mRawY = rawY;
            mStyle = style;
            mShader = getEffectShader(style);
            mShader.setColorUniform("uAccent", accent);
            mBitmapShader = new BitmapShader(content, Shader.TileMode.CLAMP,
                    Shader.TileMode.CLAMP);
            mBitmapShader.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
            mPaint.setShader(mShader);
        }

        void setProgress(float progress) {
            mProgress = progress;
            invalidate();
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            final int w = getWidth();
            final int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            mMatrix.setScale((float) w / mContent.getWidth(), (float) h / mContent.getHeight());
            mBitmapShader.setLocalMatrix(mMatrix);
            mShader.setInputShader("uContent", mBitmapShader);

            getLocationOnScreen(mLocation);
            final float cx = Math.max(0f, Math.min(w, mRawX - mLocation[0]));
            final float cy = Math.max(0f, Math.min(h, mRawY - mLocation[1]));
            final float minDim = Math.min(w, h);
            final float t = mProgress;

            mShader.setFloatUniform("uSize", w, h);
            mShader.setFloatUniform("uCenter", cx, cy);
            if (mStyle == STYLE_BURN) {
                mShader.setFloatUniform("uMinDim", minDim);
                mShader.setFloatUniform("uFront",
                        BURN_FRONT_START + (BURN_FRONT_END - BURN_FRONT_START) * t);
                mShader.setFloatUniform("uTime", t * BURN_DURATION_MS / 1000f);
            } else if (mStyle != STYLE_PULSE) {
                final float reach = Math.max(1f, farthest(cx, cy, w, h));
                mShader.setFloatUniform("uMinDim", minDim);
                mShader.setFloatUniform("uReach", reach);
                mShader.setFloatUniform("uT", t);
                if (mStyle == STYLE_PEEL) {
                    final float cornerX = cx < w * 0.5f ? w : 0f;
                    final float cornerY = cy < h * 0.5f ? h : 0f;
                    final float dx = w - 2f * cornerX;
                    final float dy = h - 2f * cornerY;
                    final float span = Math.max(1f, (float) Math.hypot(dx, dy));
                    final float radius = Math.max(2f, PEEL_RADIUS * minDim);
                    final float start = -2.5f * radius - 1f;
                    mShader.setFloatUniform("uCorner", cornerX, cornerY);
                    mShader.setFloatUniform("uDir", dx / span, dy / span);
                    mShader.setFloatUniform("uRadius", radius);
                    mShader.setFloatUniform("uFront", start + (span + radius + 1f - start) * t);
                }
            } else {
                final float reach = Math.max(1f, farthest(cx, cy, w, h));
                final float width = Math.max(1f,
                        (PULSE_WIDTH_START + PULSE_WIDTH_GROWTH * t) * minDim);
                final float radius = -2f * width
                        + (reach + 10f * width) * PULSE_CURVE.getInterpolation(t);
                mShader.setFloatUniform("uRadius", radius);
                mShader.setFloatUniform("uWidth", width);
                mShader.setFloatUniform("uBend", PULSE_BEND * minDim * (1f - 0.5f * t)
                        * smootherstep(0f, 0.08f, t));
                mShader.setFloatUniform("uChroma", PULSE_CHROMA * minDim
                        * smootherstep(0f, 0.08f, t));
                mShader.setFloatUniform("uGlow",
                        smootherstep(0f, 0.08f, t) * (1f - smootherstep(0.8f, 1f, t)));
            }
            canvas.drawPaint(mPaint);
        }
    }
}
