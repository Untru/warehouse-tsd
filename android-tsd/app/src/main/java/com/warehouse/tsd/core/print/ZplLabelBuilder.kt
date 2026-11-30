package com.warehouse.tsd.core.print

import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets

/**
 * Локальный оффлайн-генератор этикеток ZPL II (Zebra / Urovo / Godex / TSC)
 * для печати на мобильных Bluetooth-принтерах (SPP) и сетевых TCP:9100 принтерах.
 */
object ZplLabelBuilder {

    private fun clean(text: String?, maxLen: Int = 44): String {
        if (text.isNullOrBlank()) return ""
        return text
            .replace("^", " ")
            .replace("~", " ")
            .replace("\r", " ")
            .replace("\n", " ")
            .trim()
            .take(maxLen)
    }

    /**
     * Этикетка товара 58x40 мм (203 dpi, UTF-8 ^CI28, штрихкод Code128).
     */
    fun buildProductLabel(
        name: String,
        article: String,
        barcode: String,
        characteristic: String? = null,
        batchNumber: String? = null,
        expiryDate: String? = null,
        copies: Int = 1,
    ): String {
        val pq = copies.coerceIn(1, 50)
        val title = clean(name, 34)
        val art = clean(article, 24)
        val bc = clean(barcode, 32)
        val ch = clean(characteristic, 28)
        val hasSeries = !batchNumber.isNullOrBlank() || !expiryDate.isNullOrBlank()
        val seriesLine = if (hasSeries) {
            clean("Партия: ${batchNumber ?: "-"}  Годен: ${expiryDate ?: "-"}", 38)
        } else {
            ""
        }

        val lines = mutableListOf(
            "^XA",
            "^CI28",
            "^PW464",
            "^LL320",
            "^FO16,14^A0N,26,26^FD$title^FS",
            "^FO16,46^A0N,20,20^FDАрт: $art${if (ch.isNotEmpty()) " | $ch" else ""}^FS",
        )
        val bcY = if (seriesLine.isNotEmpty()) {
            lines.add("^FO16,74^A0N,18,18^FD$seriesLine^FS")
            104
        } else {
            84
        }
        lines.add("^FO24,$bcY^BY2,2,110^BCN,110,Y,N,N^FD$bc^FS")
        lines.add("^PQ$pq")
        lines.add("^XZ")
        return lines.joinToString("\n") + "\n"
    }

    /**
     * Этикетка палеты / грузового места 100x75 мм (203 dpi, Code128 + QR).
     */
    fun buildPalletLabel(
        containerId: String,
        docNumber: String,
        counterparty: String = "",
        itemsSummary: String = "",
        copies: Int = 1,
    ): String {
        val pq = copies.coerceIn(1, 20)
        val pal = clean(containerId, 28)
        val doc = clean(docNumber, 28)
        val cp = clean(counterparty, 36)
        val summary = clean(itemsSummary, 42)
        return listOf(
            "^XA",
            "^CI28",
            "^PW800",
            "^LL600",
            "^FO24,20^GB752,560,3^FS",
            "^FO44,40^A0N,44,44^FDПАЛЕТА: $pal^FS",
            "^FO44,98^A0N,26,26^FDДокумент: $doc^FS",
            "^FO44,134^A0N,24,24^FDКонтрагент: ${cp.ifEmpty { "-" }}^FS",
            "^FO44,170^A0N,22,22^FD$summary^FS",
            "^FO44,230^BY3,2,130^BCN,130,Y,N,N^FD$pal^FS",
            "^FO560,390^BQN,2,6^FDQA,$pal|$doc^FS",
            "^PQ$pq",
            "^XZ",
        ).joinToString("\n") + "\n"
    }

    /**
     * Прямая отправка ZPL на сетевой термопринтер по RAW TCP (порт 9100).
     * Вызывать на IO-диспетчере.
     */
    fun sendRawTcp(zpl: String, host: String, port: Int = 9100, timeoutMs: Int = 5_000): Int {
        val payload = zpl.toByteArray(StandardCharsets.UTF_8)
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host.trim(), port), timeoutMs)
            socket.soTimeout = timeoutMs
            socket.getOutputStream().use { out ->
                out.write(payload)
                out.flush()
            }
        }
        return payload.size
    }
}
