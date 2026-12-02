package com.warehouse.tsd.core.gs1

import java.time.YearMonth

data class ParsedBarcode(
    val raw: String,
    val isGs1: Boolean,
    val gtin: String? = null,
    val serialOrCis: String? = null,
    val batchNumber: String? = null,
    val expiryDateIso: String? = null,
) {
    /**
     * Ключи для поиска в локальной таблице barcodes:
     * - для GS1 — GTIN (14 символов, без ведущего 0 -> EAN-13, без двух нулей -> UPC-A)
     * - для обычных числовых ШК — поддержка UPC-A (12 цифр) <-> EAN-13 (0 + 12 цифр) <-> GTIN-14
     */
    val lookupCandidates: List<String>
        get() = buildList {
            if (!gtin.isNullOrBlank()) {
                add(gtin)
                if (gtin.length == 14 && gtin.startsWith("0")) {
                    add(gtin.drop(1))
                }
                if (gtin.length == 14 && gtin.startsWith("00")) {
                    add(gtin.drop(2))
                }
            }
            add(raw)
            if (raw.all { it.isDigit() }) {
                when (raw.length) {
                    12 -> {
                        add("0$raw")
                        add("00$raw")
                    }
                    13 -> {
                        if (raw.startsWith("0")) add(raw.drop(1))
                        add("0$raw")
                    }
                    14 -> {
                        if (raw.startsWith("0")) add(raw.drop(1))
                        if (raw.startsWith("00")) add(raw.drop(2))
                    }
                }
            }
        }.distinct()
}

/**
 * Лёгкий парсер GS1-128 и GS1 DataMatrix (включая «Честный ЗНАК»).
 * Поддерживает AIM-префиксы (]d2, ]C1), FNC1 (0x1D), AI (01) GTIN, (17) срок годности,
 * (10) партия и (21) серийный номер / КИЗ.
 */
object Gs1Parser {

    private const val GS = '\u001D'

    fun parse(rawInput: String): ParsedBarcode {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return ParsedBarcode(raw = "", isGs1 = false)

        val withoutAim = when {
            trimmed.startsWith("]d2") || trimmed.startsWith("]C1") || trimmed.startsWith("]Q3") ->
                trimmed.drop(3)
            else -> trimmed
        }.trimStart(GS)

        // Быстрая проверка: если это простой EAN-8 / EAN-13 / короткий артикул без AI-структуры
        if (!looksLikeGs1(withoutAim, hadAimOrGs = withoutAim != trimmed || trimmed.contains(GS))) {
            return ParsedBarcode(raw = trimmed, isGs1 = false)
        }

        var index = 0
        var gtin: String? = null
        var expiryIso: String? = null
        var batch: String? = null
        var serial: String? = null

        while (index < withoutAim.length) {
            if (withoutAim[index] == GS) {
                index++
                continue
            }
            if (index + 2 > withoutAim.length) break
            val ai = withoutAim.substring(index, index + 2)
            when (ai) {
                "01" -> {
                    if (index + 16 > withoutAim.length) break
                    gtin = withoutAim.substring(index + 2, index + 16)
                    index += 16
                }
                "17" -> {
                    if (index + 8 > withoutAim.length) break
                    val yymmdd = withoutAim.substring(index + 2, index + 8)
                    expiryIso = formatYyMmDd(yymmdd)
                    index += 8
                }
                "10" -> {
                    val end = withoutAim.indexOf(GS, startIndex = index + 2)
                        .takeIf { it >= 0 } ?: withoutAim.length
                    batch = withoutAim.substring(index + 2, end)
                    index = end + 1
                }
                "21" -> {
                    val end = withoutAim.indexOf(GS, startIndex = index + 2)
                        .takeIf { it >= 0 } ?: withoutAim.length
                    serial = withoutAim.substring(index + 2, end)
                    index = end + 1
                }
                else -> {
                    // Пропускаем неизвестный хвост до следующего FNC1 (например, криптохвост 91/92/93)
                    val nextGs = withoutAim.indexOf(GS, startIndex = index + 2)
                    if (nextGs < 0) break
                    index = nextGs + 1
                }
            }
        }

        val detectedGs1 = gtin != null
        return ParsedBarcode(
            raw = trimmed,
            isGs1 = detectedGs1,
            gtin = gtin,
            serialOrCis = serial,
            batchNumber = batch,
            expiryDateIso = expiryIso,
        )
    }

    private fun looksLikeGs1(data: String, hadAimOrGs: Boolean): Boolean {
        if (hadAimOrGs) return true
        // GS1 DataMatrix без AIM-префикса часто начинается с "01" + 14 цифр + ещё минимум 4 символа
        return data.length >= 18 && data.startsWith("01") && data.substring(2, 16).all { it.isDigit() }
    }

    private fun formatYyMmDd(yymmdd: String): String? {
        if (yymmdd.length != 6 || !yymmdd.all { it.isDigit() }) return null
        val year = 2000 + yymmdd.substring(0, 2).toInt()
        val month = yymmdd.substring(2, 4).toInt()
        val day = yymmdd.substring(4, 6).toInt()
        return runCatching {
            val period = YearMonth.of(year, month)
            (if (day == 0) period.atEndOfMonth() else period.atDay(day)).toString()
        }.getOrNull()
    }
}
