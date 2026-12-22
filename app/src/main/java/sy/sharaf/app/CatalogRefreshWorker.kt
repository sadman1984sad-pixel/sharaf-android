package sy.sharaf.app

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.net.URL

private const val REMOTE_CATALOG_URL =
    "https://raw.githubusercontent.com/sadman1984sad-pixel/sharaf-android/main/data/operator-catalog.json"

/** Refreshes carrier denominations in the background while preserving locally added operators and templates. */
class CatalogRefreshWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : Worker(appContext, workerParams) {

    override fun doWork(): Result {
        return try {
            val storage = LocalStorage(applicationContext)
            val connection = URL(REMOTE_CATALOG_URL).openConnection().apply {
                connectTimeout = 15000
                readTimeout = 15000
                setRequestProperty("User-Agent", "Sharaf-Android")
            }
            val remoteJson = connection.getInputStream().bufferedReader(Charsets.UTF_8).use { it.readText() }
            val merged = mergeRemoteDenominations(storage.loadCatalogJson(), remoteJson)
            validateCatalog(merged)
            check(storage.saveCatalogJson(merged)) { "Could not persist updated catalog" }
            val now = System.currentTimeMillis()
            storage.saveCatalogLastCheck(now)
            storage.saveCatalogLastUpdate(now)
            Result.success()
        } catch (_: Exception) {
            // Keep the last known-good catalog and let WorkManager retry when network is available.
            Result.retry()
        }
    }
}
