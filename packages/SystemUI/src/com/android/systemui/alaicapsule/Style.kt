package com.android.systemui.alaicapsule

import com.android.systemui.res.R
/** The system whose bar is copied. */
enum class Style(val key: String, val title: Int, val text: Int, val gestures: Int) {
    COLOR("color", R.string.style_color, R.string.style_color_text, R.string.gestures_color),
    ONE("one", R.string.style_one, R.string.style_one_text, R.string.gestures_one),
    ORIGIN("origin", R.string.style_origin, R.string.style_origin_text, R.string.gestures_origin),
    HARMONY("harmony", R.string.style_harmony, R.string.style_harmony_text, R.string.gestures_harmony),
    IOS("ios", R.string.style_ios, R.string.style_ios_text, R.string.gestures_ios),
}
