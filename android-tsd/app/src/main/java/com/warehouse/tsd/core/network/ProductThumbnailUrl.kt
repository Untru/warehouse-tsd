package com.warehouse.tsd.core.network

internal fun productThumbnailUrl(baseUrl: String, skuId: String, imageHash: String? = null): String {
    val path = "${baseUrl.trimEnd('/')}/media/$skuId/thumb.webp"
    return if (imageHash == null) path else "$path?h=$imageHash"
}
