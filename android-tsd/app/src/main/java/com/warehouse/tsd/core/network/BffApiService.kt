package com.warehouse.tsd.core.network

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Tag
import java.util.concurrent.TimeUnit

@Serializable
data class BadgeLoginRequestDto(
    val badgeCode: String,
    val pin: String,
    val deviceId: String,
)

@Serializable
data class OperatorAccessRule(
    val operations: List<String>,
    val warehouses: List<String>,
    val organizations: List<String>,
    val allWarehouses: Boolean,
    val allOrganizations: Boolean,
) {
    fun allows(operation: String, warehouse: String, organization: String?): Boolean =
        operation in operations && (allWarehouses || warehouse in warehouses) &&
            (allOrganizations || organization in organizations)
}

@Serializable
data class OperatorAccessSnapshot(
    val operatorId: String,
    val role: String,
    val accessRules: List<OperatorAccessRule>,
)

@Serializable
data class OperatorSummaryDto(
    val operatorId: String,
    val external1cId: String = "",
    val displayName: String,
    val role: String,
    val allowedWarehouses: List<String> = emptyList(),
    val allowedOrganizations: List<String> = emptyList(),
    val allowedDocTypes: List<String> = emptyList(),
    val accessRules: List<OperatorAccessRule>? = null,
)

@Serializable
data class AuthResponseDto(
    val accessToken: String,
    val refreshToken: String,
    val expiresAt: String,
    val operator: OperatorSummaryDto,
)

@Serializable
data class OfflineOperatorDto(
    val operatorId: String,
    val displayName: String,
    val role: String,
    val badgeSha256: String,
    val pinArgon2Hash: String,
    val active: Boolean = true,
    val allowedWarehouses: List<String> = emptyList(),
    val allowedOrganizations: List<String> = emptyList(),
    val allowedDocTypes: List<String> = emptyList(),
    val accessRules: List<OperatorAccessRule>? = null,
)

@Serializable
data class ProductDto(
    val skuId: String,
    val article: String,
    val name: String,
    val baseUnit: String = "шт",
    val trackExpiry: Boolean = false,
    val trackMarking: Boolean = false,
    val seriesPolicy: String = "NONE",
    val imageHash: String? = null,
    val deleted: Boolean = false,
)

@Serializable
data class CharacteristicDto(
    val characteristicId: String,
    val skuId: String,
    val name: String,
    val code: String? = null,
)

@Serializable
data class PackageDto(
    val packageId: String,
    val skuId: String,
    val name: String,
    val multiplier: Double = 1.0,
    val isDefault: Boolean = false,
)

@Serializable
data class BarcodeDto(
    val barcode: String,
    val skuId: String,
    val characteristicId: String? = null,
    val packageId: String? = null,
    val multiplier: Double = 1.0,
    val unitName: String = "шт",
)

@Serializable
data class SeriesBreakdownDto(
    val batchNumber: String? = null,
    val expiryDate: String? = null,
    val qty: Double = 0.0,
    val isNewSeries: Boolean = false,
)

@Serializable
data class DocumentLineDto(
    val lineId: String,
    val skuId: String,
    val article: String = "",
    val productName: String = "",
    val baseUnit: String = "шт",
    val seriesPolicy: String = "NONE",
    val imageHash: String? = null,
    val characteristicId: String? = null,
    val characteristicName: String? = null,
    val expectedCellId: String? = null,
    val routeOrder: Int = 0,
    val expectedExpiryDate: String? = null,
    val plannedBatchNumber: String? = null,
    val plannedExpiryDate: String? = null,
    val seriesBreakdown: List<SeriesBreakdownDto> = emptyList(),
    val shortageReported: Boolean = false,
    val plannedQtyHidden: Boolean = false,
    val recountRequired: Boolean = false,
    val recountBy: String? = null,
    val plannedQty: Double? = null,
    val actualQty: Double = 0.0,
    val conflictState: String = "NONE",
)

@Serializable
data class WarehouseDocumentDto(
    val docId: String,
    val docNumber: String,
    val docType: String = "RECEIVING",
    val status: String = "NEW",
    val warehouseId: String = "",
    val warehouseName: String? = null,
    val organizationId: String? = null,
    val organizationName: String? = null,
    val assignedOperatorId: String? = null,
    val counterpartyName: String? = null,
    val allowUnexpectedSku: Boolean = true,
    val allowOverReceipt: Boolean = false,
    val blindCount: Boolean = false,
    val usePallets: Boolean = false,
    val external1cRef: String? = null,
    val version: Long = 1L,
    val activeOperators: List<String> = emptyList(),
    val activeOperatorNames: List<String> = emptyList(),
    val documentDate: String? = null,
    val previousReceiptNumber: String? = null,
    val nativePickingAvailable: Boolean = false,
    val nativePickingReason: String? = null,
    val lines: List<DocumentLineDto> = emptyList(),
)

@Serializable
data class DeltaSyncResponseDto(
    val operatorAccess: OperatorAccessSnapshot? = null,
    val receivingPlanSnapshot: Boolean = false,
    val cursor: Long,
    val hasMore: Boolean = false,
    val products: List<ProductDto> = emptyList(),
    val characteristics: List<CharacteristicDto> = emptyList(),
    val packages: List<PackageDto> = emptyList(),
    val barcodes: List<BarcodeDto> = emptyList(),
    val operators: List<OfflineOperatorDto> = emptyList(),
    val documents: List<WarehouseDocumentDto> = emptyList(),
)

@Serializable
@OptIn(ExperimentalSerializationApi::class)
data class ScanEventPayloadDto(
    @EncodeDefault(EncodeDefault.Mode.NEVER) val warehouseId: String? = null,
    val lineId: String? = null,
    val eventId: String,
    val docId: String,
    val operatorId: String,
    val deviceId: String,
    val skuId: String? = null,
    val characteristicId: String? = null,
    val packageId: String? = null,
    val packageQty: Double? = null,
    val rawBarcode: String,
    val gtin: String? = null,
    val serialOrCis: String? = null,
    val batchNumber: String? = null,
    val expiryDate: String? = null,
    val cellId: String? = null,
    val containerId: String? = null,
    val qtyDelta: Double,
    val source: String,
    val scannedAt: String,
    val fillRemaining: Boolean = false,
)

@Serializable
data class PushEventsRequestDto(
    val events: List<ScanEventPayloadDto>,
)

@Serializable
data class EventAckDto(
    val eventId: String,
    val status: String,
    val message: String? = null,
    val code: String? = null,
)

@Serializable
data class PushEventsResponseDto(
    val acks: List<EventAckDto> = emptyList(),
    val updatedDocuments: List<WarehouseDocumentDto> = emptyList(),
)

@Serializable
@OptIn(ExperimentalSerializationApi::class)
data class CompleteDocumentRequestDto(
    @EncodeDefault(EncodeDefault.Mode.NEVER) val warehouseId: String? = null,
    val acceptDiscrepancies: Boolean = false,
    val forceWithStaleParticipants: Boolean = false,
    val comment: String = "",
)

@Serializable
data class CompleteDocumentResponseDto(
    val docId: String,
    val status: String,
    val external1cDocRef: String,
    val document: WarehouseDocumentDto? = null,
    val receiptNumber: String? = null,
)

data class ResponseTimeout(val seconds: Int)

@Serializable
data class StaleParticipantDto(
    val operatorId: String,
    val displayName: String,
    val lastSeenAt: String = "",
    val offlineSeconds: Int = 0,
)

@Serializable
data class DiscrepancyDto(
    val skuId: String,
    val article: String = "",
    val productName: String = "",
    val plannedQty: Double = 0.0,
    val actualQty: Double = 0.0,
    val conflictState: String = "SHORTAGE",
)

@Serializable
data class ApiErrorDetailsDto(
    val discrepancies: List<DiscrepancyDto> = emptyList(),
    val staleParticipants: List<StaleParticipantDto> = emptyList(),
)

@Serializable
data class ApiErrorDto(
    val code: String = "ERROR",
    val message: String = "Ошибка сервера",
    val details: ApiErrorDetailsDto? = null,
)

@Serializable
data class DeviceLogPayloadDto(
    val operatorId: String? = null,
    val appVersion: String = "0.2.0-poc",
    val logText: String,
)

@Serializable
data class ReportShortageRequestDto(
    val comment: String = "Товар отсутствует в ячейке",
)

@Serializable
data class TransferRequestDto(
    val fromCell: String,
    val toCell: String,
    val rawBarcode: String,
    val qty: Double,
)

@Serializable
data class TransferResponseDto(
    val movementId: String,
    val skuId: String,
    val fromCell: String,
    val toCell: String,
    val qty: Double,
    val fromCellRemaining: Double = 0.0,
    val toCellQty: Double = 0.0,
)

@Serializable
data class LookupCellItemDto(
    val skuId: String = "",
    val productName: String = "",
    val baseUnit: String = "шт",
    val expiryDate: String? = null,
    val qty: Double = 0.0,
)

@Serializable
data class LookupStockByCellDto(
    val cellCode: String = "",
    val expiryDate: String? = null,
    val qty: Double = 0.0,
)

@Serializable
data class LookupStockByWarehouseDto(
    val warehouseName: String,
    val qty: Double,
)

@Serializable
data class LookupResponseDto(
    val type: String,
    val cellCode: String? = null,
    val zone: String? = null,
    val items: List<LookupCellItemDto> = emptyList(),
    val product: ProductDto? = null,
    val totalQty: Double = 0.0,
    val stockByCell: List<LookupStockByCellDto> = emptyList(),
    val stockByWarehouse: List<LookupStockByWarehouseDto>? = null,
)

@Serializable
data class RecountRequestDto(
    val countedQty: Double,
)

@Serializable
data class PrintLabelRequestDto(
    val labelType: String = "PRODUCT",
    val skuId: String? = null,
    val containerId: String? = null,
    val docNumber: String? = null,
    val counterparty: String? = null,
    val copies: Int = 1,
    val printerHost: String? = null,
    val printerPort: Int = 9100,
)

@Serializable
data class PrintLabelResponseDto(
    val jobId: String,
    val mode: String,
    val labelType: String,
    val copies: Int = 1,
    val zpl: String,
)

@Serializable
data class FreeOperationItemDto(
    val skuId: String,
    val article: String = "",
    val productName: String = "",
    val barcode: String = "",
    val baseUnit: String = "шт",
    val qty: Double = 1.0,
    val batchNumber: String? = null,
    val expiryDate: String? = null,
    val characteristicId: String? = null,
    val misSortDirection: String? = null,
)

@Serializable
data class FreeOperationPayloadDto(
    val clientOpId: String,
    val opType: String,
    val sectionCode: String = "",
    val reason: String = "",
    val comment: String = "",
    val createdAt: String = "",
    val items: List<FreeOperationItemDto> = emptyList(),
)

@Serializable
data class SyncFreeOpsRequestDto(
    val warehouseId: String? = null,
    val organizationId: String? = null,
    val operations: List<FreeOperationPayloadDto> = emptyList(),
    val retryAware: Boolean = false,
)

@Serializable
data class FreeOpAckDto(
    val clientOpId: String,
    val draftId: String = "",
    val status: String,
    val message: String? = null,
)

@Serializable
data class SyncFreeOpsResponseDto(
    val acks: List<FreeOpAckDto> = emptyList(),
    val createdCount: Int = 0,
)

@Serializable
data class TerminalPingDto(val terminalSyncVersion: Int = 0)

@Serializable
data class TerminalPageRequestDto(val scope: String, val batchId: String, val limit: Int = 50)

@Serializable
data class TerminalAckRequestDto(val scope: String, val batchId: String)

@Serializable
data class TerminalPageDto(
    val scope: String,
    val batchId: String,
    val reset: Boolean = false,
    val snapshot: Boolean = false,
    val snapshotComplete: Boolean = false,
    val hasMore: Boolean = false,
    val documents: List<WarehouseDocumentDto> = emptyList(),
    val removedIds: List<String> = emptyList(),
    val operatorAccess: OperatorAccessSnapshot? = null,
    val products: List<ProductDto> = emptyList(),
    val characteristics: List<CharacteristicDto> = emptyList(),
    val packages: List<PackageDto> = emptyList(),
    val barcodes: List<BarcodeDto> = emptyList(),
    val warehouseId: String,
    val parts: Int = 0,
    val sha256: String = "",
)

@Serializable
data class TerminalPartRequestDto(val scope: String, val batchId: String, val part: Int)

@Serializable
data class TerminalPartDto(val scope: String, val batchId: String, val part: Int, val data: String)

interface BffApiService {

    @GET("ping")
    suspend fun terminalPing(): TerminalPingDto

    @POST("terminal/sync/page")
    suspend fun terminalPage(@Body request: TerminalPageRequestDto): TerminalPageDto

    @POST("terminal/sync/part")
    suspend fun terminalPart(@Body request: TerminalPartRequestDto): TerminalPartDto

    @POST("terminal/sync/ack")
    suspend fun terminalAck(@Body request: TerminalAckRequestDto): Unit

    @POST("auth/badge-login")
    suspend fun badgeLogin(@Body request: BadgeLoginRequestDto): AuthResponseDto

    @GET("sync/bootstrap")
    suspend fun getBootstrap(@Query("warehouseId") warehouseId: String): DeltaSyncResponseDto

    @GET("sync/delta")
    suspend fun getDelta(
        @Query("warehouseId") warehouseId: String,
        @Query("sinceCursor") sinceCursor: Long,
    ): DeltaSyncResponseDto

    @POST("sync/events")
    suspend fun pushEvents(@Body request: PushEventsRequestDto): PushEventsResponseDto

    @POST("docs/{docId}/join")
    suspend fun joinDocument(@Path("docId") docId: String): WarehouseDocumentDto

    @POST("docs/{docId}/complete")
    suspend fun completeDocument(
        @Path("docId") docId: String,
        @Body request: CompleteDocumentRequestDto,
        @Tag responseTimeout: ResponseTimeout = ResponseTimeout(60),
    ): CompleteDocumentResponseDto

    @POST("docs/{docId}/lines/{lineId}/report-shortage")
    suspend fun reportShortage(
        @Path("docId") docId: String,
        @Path("lineId") lineId: String,
        @Body request: ReportShortageRequestDto,
    ): WarehouseDocumentDto

    @POST("docs/{docId}/lines/{lineId}/recount")
    suspend fun submitLineRecount(
        @Path("docId") docId: String,
        @Path("lineId") lineId: String,
        @Body request: RecountRequestDto,
    ): WarehouseDocumentDto

    @POST("print/label")
    suspend fun printLabel(@Body request: PrintLabelRequestDto): PrintLabelResponseDto

    @POST("ops/transfer")
    suspend fun transferStock(@Body request: TransferRequestDto): TransferResponseDto

    @POST("free-ops/sync")
    suspend fun syncFreeOperations(@Body request: SyncFreeOpsRequestDto): SyncFreeOpsResponseDto

    @GET("lookup")
    suspend fun lookupCode(@Query("code") code: String): LookupResponseDto

    @POST("diagnostics/logs")
    suspend fun uploadDiagnostics(@Body request: DeviceLogPayloadDto): Unit
}

object BffClientFactory {

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    /**
     * Создаёт OkHttpClient с поддержкой двух режимов авторизации:
     * 1) Прямой режим 1С (Basic Auth): если указан basicUser, отправляется
     *    Authorization: Basic <login:pass> (для IIS/Apache публикации 1С),
     *    а токен смены сотрудника передаётся в X-Operator-Token.
     * 2) Режим BFF: если basicUser пуст, отправляется Authorization: Bearer <jwt> + X-Operator-Token.
     */
    fun createOkHttpClient(
        deviceTokenProvider: () -> String,
        accessTokenProvider: () -> String?,
        basicUserProvider: () -> String = { "" },
        basicPasswordProvider: () -> String = { "" },
        readTimeoutSec: Long = 15L,
        terminalIdentity: (HttpUrl) -> TerminalInstallation? = { null },
    ): OkHttpClient {
        val logging = HttpLoggingInterceptor().apply {
            level = HttpLoggingInterceptor.Level.BASIC
            redactHeader(TSD_KEY_HEADER)
            redactHeader(TSD_INSTALL_HEADER)
        }
        return ConnectionSimulation.newClientBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val reqBuilder = chain.request().newBuilder()
                    .header("X-Device-Token", deviceTokenProvider())
                val basicUser = basicUserProvider().trim()
                val jwt = accessTokenProvider()?.takeIf { it.isNotBlank() }
                if (basicUser.isNotEmpty()) {
                    reqBuilder.header("Authorization", Credentials.basic(basicUser, basicPasswordProvider()))
                    if (jwt != null) {
                        reqBuilder.header("X-Operator-Token", jwt)
                    }
                } else if (jwt != null) {
                    reqBuilder.header("Authorization", "Bearer $jwt")
                    reqBuilder.header("X-Operator-Token", jwt)
                }
                val timeout = chain.request().tag(ResponseTimeout::class.java)
                val requestChain = if (timeout == null) chain else chain.withReadTimeout(timeout.seconds, TimeUnit.SECONDS)
                requestChain.proceed(reqBuilder.build())
            }
            .addInterceptor(logging)
            .addNetworkInterceptor(terminalIdentityInterceptor(terminalIdentity))
            .build()
    }

    fun create(
        baseUrl: String,
        deviceTokenProvider: () -> String,
        accessTokenProvider: () -> String?,
        basicUserProvider: () -> String = { "" },
        basicPasswordProvider: () -> String = { "" },
        terminalIdentity: (HttpUrl) -> TerminalInstallation? = { null },
    ): BffApiService {
        val normalizedUrl = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
        val okHttp = createOkHttpClient(
            deviceTokenProvider = deviceTokenProvider,
            accessTokenProvider = accessTokenProvider,
            basicUserProvider = basicUserProvider,
            basicPasswordProvider = basicPasswordProvider,
            terminalIdentity = terminalIdentity,
        )

        return Retrofit.Builder()
            .baseUrl(normalizedUrl)
            .client(okHttp)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(BffApiService::class.java)
    }
}
