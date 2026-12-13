package com.almog.spotv

import android.content.Context

/** Settings that belong to the TV app itself (the lyrics engine keeps its own keys). */
object TvPrefs {
    const val LYRICS_STYLE = "lyrics_style"          // "classic" | "kinetic"
    const val BEAT_PULSE = "kinetic_beat_pulse"      // Boolean
    const val POSTER = "kinetic_poster"              // Boolean
    const val DEPTH_BLUR = "kinetic_depth_blur"      // Boolean
    const val LIVING_BG = "kinetic_living_bg"        // Boolean
    const val DRIFT = "ui_drift"                     // Boolean (burn-in protection)
    const val AMBIENT_MINUTES = "ui_ambient_minutes" // Int, 0 = off
    const val INTRO = "ui_song_intro"                // Boolean

    const val REDUCED_MOTION = "ui_reduced_motion"
    const val VIEWING_MODE = "ui_viewing_mode"

    fun prefs(c: Context) = c.getSharedPreferences(Constants.PREF_NAME, Context.MODE_PRIVATE)
}

enum class ViewingMode(val id: String, val label: String, val showsLyrics: Boolean) {
    CLASSIC("classic", "Classic", true),
    IMMERSIVE("immersive", "Immersive lyrics", true),
    CINEMATIC("cinematic", "Showtime", false),
    MINIMAL("minimal", "Minimal", false);

    companion object {
        fun fromId(id: String?) = entries.firstOrNull { it.id == id } ?: CLASSIC
    }
}
