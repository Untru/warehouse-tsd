package com.warehouse.tsd.feature.receiving

import com.warehouse.tsd.core.database.AcceptedLineSeries
import com.warehouse.tsd.core.database.DocumentEntity
import com.warehouse.tsd.core.mdm.MdmConfig
import com.warehouse.tsd.core.network.isDirectTerminalEndpoint
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Locale

internal const val MAX_QUANTITY_INPUT_LENGTH = 15

private val decimalQuantity = Regex("(?:[0-9]+(?:[.,][0-9]{1,6})?|[.,][0-9]{1,6})")

internal fun clampLineRemoval(requested: Double, available: Double): Double =
    if (requested < 0.0) requested.coerceAtLeast(-available.coerceAtLeast(0.0)) else requested

internal fun parseLineQuantity(text: String, maxFractionDigits: Int = 6): Double? {
    val amount = text.trim()
    if (amount.length > MAX_QUANTITY_INPUT_LENGTH || !decimalQuantity.matches(amount)) return null
    val normalized = amount.replace(',', '.')
    if (normalized.substringAfter('.', "").length > maxFractionDigits) return null
    return normalized.toDoubleOrNull()
}

internal fun quantityDelta(total: Double, current: Double): Double =
    (total.toBigDecimal() - current.toBigDecimal()).setScale(6, RoundingMode.HALF_UP).toDouble()

internal fun formatLineQuantity(value: Double, languageCode: String): String =
    NumberFormat.getNumberInstance(Locale.forLanguageTag(languageCode)).apply {
        isGroupingUsed = false
        maximumFractionDigits = 6
    }.format(value)

internal fun exceedsRemainingPlan(delta: Double, actual: Double, planned: Double): Boolean =
    delta > 0.0 && quantityDelta(planned, actual) + 1e-9 < delta

internal fun allocateSeriesReduction(
    quantity: Double,
    acceptedSeries: List<AcceptedLineSeries>,
): List<AcceptedLineSeries>? {
    var remaining = quantity.toBigDecimal()
    val reductions = mutableListOf<AcceptedLineSeries>()
    for (series in acceptedSeries) {
        if (remaining.signum() <= 0) break
        val required = remaining.min(series.quantity.toBigDecimal())
        if (required.signum() > 0) {
            reductions.add(series.copy(quantity = required.toDouble()))
            remaining -= required
        }
    }
    return reductions.takeIf { remaining.toDouble() <= 1e-9 }
}

internal fun DocumentEntity.isDirectShipment(config: MdmConfig): Boolean =
    docType == "SHIPPING" && config.isDirectTerminalEndpoint()

internal fun DocumentEntity.canEditLines(config: MdmConfig): Boolean =
    (status == "NEW" || status == "IN_PROGRESS") && (!isDirectShipment(config) || nativePickingAvailable)
