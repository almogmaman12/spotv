package com.almog.spotv

/** Shared lyric presentation settings, scoped to the Radio application sandbox. */
object Constants {
    const val PREF_NAME = "SpotvRadioLyrics"
    const val PREF_KEY_LYRICS_FONT_SIZE = "lyrics_font_size_sp"
    const val PREF_KEY_LYRICS_SIZE_PERCENT = "lyrics_size_percent"
    const val PREF_KEY_LYRICS_OFFSET_MS = "lyrics_offset_ms"
    val SPICY_LYRICS_API_KEY: String = BuildConfig.SPICY_LYRICS_API_KEY
}
