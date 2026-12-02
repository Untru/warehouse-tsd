package com.warehouse.tsd

import android.app.Application
import android.content.Context
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.room.Room
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.warehouse.tsd.core.auth.AuthRepository
import com.warehouse.tsd.core.database.terminalMigration
import com.warehouse.tsd.core.database.terminalSchemaMigration
import com.warehouse.tsd.core.database.WarehouseDatabase
import com.warehouse.tsd.core.feedback.WarehouseFeedbackManager
import com.warehouse.tsd.core.mdm.MdmConfigRepository
import com.warehouse.tsd.core.network.ConnectionSimulation
import com.warehouse.tsd.core.network.BffClientFactory
import com.warehouse.tsd.core.network.TerminalInstallations
import com.warehouse.tsd.core.scanner.ScanInputRouter
import com.warehouse.tsd.core.sync.SyncManager
import com.warehouse.tsd.core.update.OtaUpdateManager

class WarehouseTsdApplication : Application(), SingletonImageLoader.Factory {

    lateinit var database: WarehouseDatabase
        private set
    lateinit var mdmConfigRepository: MdmConfigRepository
        private set
    private lateinit var terminalInstallations: TerminalInstallations
    lateinit var authRepository: AuthRepository
        private set
    lateinit var syncManager: SyncManager
        private set
    lateinit var scanInputRouter: ScanInputRouter
        private set
    lateinit var feedbackManager: WarehouseFeedbackManager
        private set
    lateinit var otaUpdateManager: OtaUpdateManager
        private set

    override fun onCreate() {
        super.onCreate()
        ConnectionSimulation.restore(this)

        val oldOperatorId = getSharedPreferences(AuthRepository.SESSION_PREFS, Context.MODE_PRIVATE)
            .getString("operatorId", null)
        database = Room.databaseBuilder(
            applicationContext,
            WarehouseDatabase::class.java,
            "warehouse_tsd_v2.db",
        ).addMigrations(object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE scan_events_outbox ADD COLUMN lineId TEXT")
            }
        }, object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE operators ADD COLUMN accessRulesJson TEXT")
            }
        }, terminalMigration(oldOperatorId), terminalSchemaMigration(oldOperatorId), object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE documents ADD COLUMN documentDate TEXT")
            }
        }, object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE documents ADD COLUMN previousReceiptNumber TEXT")
                db.execSQL("ALTER TABLE documents ADD COLUMN nativePickingAvailable INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE documents ADD COLUMN nativePickingReason TEXT")
            }
        }).build()

        mdmConfigRepository = MdmConfigRepository(applicationContext)
        terminalInstallations = TerminalInstallations(applicationContext)
        authRepository = AuthRepository(applicationContext, database.warehouseDao(), mdmConfigRepository, terminalInstallations)
        syncManager = SyncManager(applicationContext, database, mdmConfigRepository, authRepository, terminalInstallations)
        scanInputRouter = ScanInputRouter(applicationContext)
        feedbackManager = WarehouseFeedbackManager(applicationContext)
        otaUpdateManager = OtaUpdateManager(applicationContext) { url ->
            terminalInstallations.requestIdentity(mdmConfigRepository.config.value, url)
        }
    }

    /**
     * Общий Coil ImageLoader с поддержкой Basic Auth (для прямой загрузки фото товаров из 1С)
     * и X-Device-Token / X-Operator-Token.
     */
    override fun newImageLoader(context: Context): ImageLoader {
        val okHttp = BffClientFactory.createOkHttpClient(
            deviceTokenProvider = { mdmConfigRepository.config.value.deviceToken },
            accessTokenProvider = { authRepository.session.value?.accessToken },
            basicUserProvider = { mdmConfigRepository.config.value.httpBasicUser },
            basicPasswordProvider = { mdmConfigRepository.config.value.httpBasicPassword },
            readTimeoutSec = 10L,
            terminalIdentity = { terminalInstallations.requestIdentity(mdmConfigRepository.config.value, it) },
        )
        return ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { okHttp }))
            }
            .build()
    }
}
