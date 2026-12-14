package com.kk.ai_image_generator_app

import kotlin.math.sqrt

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

    fun label(ratio: String, resolution: String, source: Pair<Int, Int>?): String? {
        val pixels = when (resolution) {
            "1K" -> 1024 * 1024
            "2K" -> 2048 * 2048
            "high" -> 3_240_000
            else -> 1_440_000
        }
        if (!ratio.startsWith("original")) {
            val (width, height) = ratio.split(':').map(String::toInt)
            val unit = sqrt(pixels.toDouble() / (width * height)).toInt()
            return "${width * unit}×${height * unit}"
        }
        val (width, height) = source ?: return null
        val original = width.toDouble() / height
        val aspect = when (ratio) {
            "original-h" -> if (original == 1.0) 4.0 / 3 else maxOf(original, 1 / original)
            "original-v" -> if (original == 1.0) 3.0 / 4 else minOf(original, 1 / original)
            else -> original
        }.coerceIn(0.125, 8.0)
        val outputWidth = sqrt(pixels * aspect).toInt()
        val outputHeight = sqrt(pixels / aspect).toInt()
        return "${minOf(outputWidth, outputHeight * 8)}×${minOf(outputHeight, outputWidth * 8)}"
    }
}
