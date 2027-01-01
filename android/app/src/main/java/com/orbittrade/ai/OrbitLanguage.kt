package com.orbittrade.ai

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf

/** The selected presentation language. Persian remains the default. */
val LocalOrbitLanguage = staticCompositionLocalOf { "fa" }

fun orbitCurrentLanguage(context: Context): String =
    context.getSharedPreferences("orbit_language", Context.MODE_PRIVATE)
        .getString("language", "fa")
        ?.takeIf { it == "en" } ?: "fa"
