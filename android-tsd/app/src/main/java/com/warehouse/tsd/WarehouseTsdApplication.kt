package com.warehouse.tsd

import android.app.Application
import androidx.room.Room
import com.warehouse.tsd.core.auth.AuthRepository
import com.warehouse.tsd.core.database.WarehouseDatabase
import com.warehouse.tsd.core.feedback.WarehouseFeedbackManager
import com.warehouse.tsd.core.mdm.MdmConfigRepository
import com.warehouse.tsd.core.scanner.ScanInputRouter
import com.warehouse.tsd.core.sync.SyncManager
import com.warehouse.tsd.core.update.OtaUpdateManager

class WarehouseTsdApplication : Application() {

    lateinit var database: WarehouseDatabase
        private set
    lateinit var mdmConfigRepository: MdmConfigRepository
        private set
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

        database = Room.databaseBuilder(
            applicationContext,
            WarehouseDatabase::class.java,
            "warehouse_tsd_v2.db",
        ).fallbackToDestructiveMigration().build()

        mdmConfigRepository = MdmConfigRepository(applicationContext)
        authRepository = AuthRepository(applicationContext, database.warehouseDao(), mdmConfigRepository)
        syncManager = SyncManager(applicationContext, database.warehouseDao(), mdmConfigRepository, authRepository)
        scanInputRouter = ScanInputRouter(applicationContext)
        feedbackManager = WarehouseFeedbackManager(applicationContext)
        otaUpdateManager = OtaUpdateManager(applicationContext)
    }
}
