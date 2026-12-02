package com.warehouse.tsd.feature.receiving

internal fun clampLineRemoval(requested: Double, available: Double): Double =
    if (requested < 0.0) requested.coerceAtLeast(-available.coerceAtLeast(0.0)) else requested

internal fun parseLineQuantity(text: String): Double? =
    text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
