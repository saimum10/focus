package com.focus.app.domain

enum class RemoveMethod { Uninstall, ShizukuUninstall, OwnerDisable }

data class RemovedApp(val packageName: String, val label: String, val method: RemoveMethod)

data class ManagedApp(val packageName: String, val label: String, val system: Boolean, val locked: Boolean)

data class DeviceHealth(
    val storageFree: Long, val storageTotal: Long, val ramFree: Long, val ramTotal: Long,
    val batteryPercent: Int, val temperatureC: Float, val batteryHealthy: Boolean, val charging: Boolean,
    val android: String, val patch: String, val owner: Boolean, val shizuku: Boolean,
)

/** Blocking platform calls; a result is true only when read back. */
interface PackageOps {
    fun isSystem(packageName: String): Boolean
    fun remove(packageName: String, method: RemoveMethod): Boolean
    fun restore(packageName: String, method: RemoveMethod): Boolean
    fun health(): DeviceHealth
}

interface RemovedAppsStore {
    suspend fun load(): List<RemovedApp>
    suspend fun save(apps: List<RemovedApp>)
}

interface AppManagement {
    suspend fun apps(): List<ManagedApp>
    suspend fun removed(): List<RemovedApp>
    suspend fun remove(app: ManagedApp): Boolean
    suspend fun restore(app: RemovedApp): Boolean
    suspend fun health(): DeviceHealth
}
