package com.warehouse.tsd.core.network

import org.junit.Assert.assertEquals
import org.junit.Test

class ProductThumbnailUrlTest {
    @Test
    fun keepsPublicationPathAndAddsOnlyOneSlash() {
        val base = "https://example.test/ber710_tsd/hs/tsd/v1"
        assertEquals("$base/media/product/thumb.webp?h=0", productThumbnailUrl("$base/", "product", "0"))
        assertEquals("$base/media/product/thumb.webp", productThumbnailUrl(base, "product"))
    }
}
