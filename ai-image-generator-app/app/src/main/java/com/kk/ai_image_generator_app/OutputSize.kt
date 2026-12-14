package com.kk.ai_image_generator_app

internal object OutputSize {
    fun ratioFamily(ratio: String) = when (ratio) {
        "original-h", "original-v" -> "original"
        "3:4" -> "4:3"
        "9:16" -> "16:9"
        else -> ratio
    }

    fun direction(ratio: String) = when (ratio) {
        "original-v", "3:4", "9:16" -> "portrait"
        "original-h", "4:3", "16:9" -> "landscape"
        else -> "source"
    }

    fun outputRatio(family: String, direction: String) = when (family) {
        "original" -> when (direction) {
            "landscape" -> "original-h"
            "portrait" -> "original-v"
            else -> "original"
        }
        "1:1" -> family
        else -> if (direction == "portrait") family.split(':').reversed().joinToString(":") else family
    }

    fun resolutionTier(resolution: String?) = when (resolution) {
        "2K", "high" -> "2K"
        else -> "1K"
    }
}
