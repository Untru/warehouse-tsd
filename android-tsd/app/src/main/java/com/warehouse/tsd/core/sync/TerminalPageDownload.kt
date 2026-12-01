package com.warehouse.tsd.core.sync

import com.warehouse.tsd.core.network.BffClientFactory
import com.warehouse.tsd.core.network.TerminalPageDto
import com.warehouse.tsd.core.network.TerminalPartDto
import com.warehouse.tsd.core.network.TerminalPartRequestDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.decodeFromStream
import java.io.File
import java.security.MessageDigest
import java.util.Base64

@OptIn(ExperimentalSerializationApi::class)
internal suspend fun downloadTerminalPage(
    envelope: TerminalPageDto,
    fetchPart: suspend (TerminalPartRequestDto) -> TerminalPartDto,
    cacheDirectory: File,
    verifyContext: () -> Unit,
): TerminalPageDto {
    if (envelope.parts == 0) return envelope
    require(envelope.parts > 0 && envelope.batchId.isNotBlank() && envelope.sha256.matches(Regex("[0-9a-fA-F]{64}"))) {
        "Invalid terminal document parts"
    }
    return withContext(Dispatchers.IO) {
        val temporary = File.createTempFile("terminal-page-", ".json", cacheDirectory)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            temporary.outputStream().buffered().use { output ->
                repeat(envelope.parts) { index ->
                    verifyContext()
                    val part = fetchPart(TerminalPartRequestDto(envelope.scope, envelope.batchId, index))
                    require(part.scope == envelope.scope && part.batchId == envelope.batchId && part.part == index) {
                        "Unexpected terminal document part"
                    }
                    val bytes = Base64.getDecoder().decode(part.data)
                    require(bytes.isNotEmpty() && bytes.size <= 512 * 1024) { "Invalid terminal document part size" }
                    digest.update(bytes)
                    output.write(bytes)
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            require(actual.equals(envelope.sha256, ignoreCase = true)) { "Terminal page checksum mismatch" }
            val page = temporary.inputStream().buffered().use {
                BffClientFactory.json.decodeFromStream<TerminalPageDto>(it)
            }
            require(page.scope == envelope.scope && page.batchId == envelope.batchId && page.parts == 0 &&
                page.warehouseId == envelope.warehouseId && page.reset == envelope.reset &&
                page.snapshot == envelope.snapshot && page.snapshotComplete == envelope.snapshotComplete &&
                page.hasMore == envelope.hasMore) { "Unexpected assembled terminal page" }
            page
        } finally {
            temporary.delete()
        }
    }
}
