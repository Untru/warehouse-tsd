package com.warehouse.tsd.core.sync

import com.warehouse.tsd.core.auth.AuthRepository
import com.warehouse.tsd.core.network.BffClientFactory
import com.warehouse.tsd.core.network.TerminalPageDto
import com.warehouse.tsd.core.network.TerminalPartDto
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import kotlin.io.path.createTempDirectory

class TerminalPageDownloadTest {
    @Test
    fun splitPageUsesOrderedDecodedBytesAndChecksItsChecksum() = runTest {
        val page = TerminalPageDto(
            scope = "epoch", batchId = "batch", reset = true, snapshot = true, snapshotComplete = true,
            warehouseId = "warehouse", removedIds = listOf("old", "кириллица"),
        )
        val json = BffClientFactory.json.encodeToString(page)
        val bytes = json.encodeToByteArray()
        val parts = bytes.asList().chunked(13).map { it.toByteArray() }
        val envelope = page.copy(removedIds = emptyList(), parts = parts.size, sha256 = AuthRepository.sha256Hex(json))
        val requested = mutableListOf<Int>()
        val temporary = createTempDirectory().toFile()
        try {
            val decoded = downloadTerminalPage(envelope, { request ->
                requested += request.part
                TerminalPartDto(request.scope, request.batchId, request.part, Base64.getEncoder().encodeToString(parts[request.part]))
            }, temporary) {}
            assertEquals(parts.indices.toList(), requested)
            assertEquals(page, decoded)
            assertTrue(temporary.listFiles().orEmpty().isEmpty())

            val corrupt = runCatching {
                downloadTerminalPage(envelope, { request ->
                    TerminalPartDto(request.scope, request.batchId, request.part, "YQ==")
                }, temporary) {}
            }
            assertEquals("Terminal page checksum mismatch", corrupt.exceptionOrNull()?.message)
            assertTrue(temporary.listFiles().orEmpty().isEmpty())
        } finally {
            temporary.deleteRecursively()
        }
    }
}
