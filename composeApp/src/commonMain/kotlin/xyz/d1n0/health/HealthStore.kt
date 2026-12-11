package xyz.d1n0.health

import androidx.compose.runtime.Composable
import xyz.d1n0.lib.health.LifeLogData

enum class HealthStoreAvailability {
	AVAILABLE,

	/** The phone has the store, but it needs installing or updating first, e.g. Health Connect on Android 13. */
	NEEDS_UPDATE,
	UNAVAILABLE,
}

/** What [HealthStore.write] wrote. Re-importing replaces earlier records of the same times. */
data class HealthWriteSummary(
	val stepRecords: Int,
	val dayStepTotals: Int,
	val heartRateRecords: Int,
	val sleepSessions: Int,
	val spo2Records: Int,
)

/**
 * The phone's health data store (Health Connect on Android), where the LifeLog import writes.
 * Write only, nothing is read back.
 */
interface HealthStore {
	suspend fun availability(): HealthStoreAvailability

	suspend fun hasPermissions(): Boolean

	/** Writes [data], tagged with the watch's [model] name. Throws when the store refuses it. */
	suspend fun write(data: LifeLogData, model: String): HealthWriteSummary

	/**
	 * Saves the raw transfer of a read as a text file the user can share, e.g. in Downloads.
	 * @return where it was saved, for the user, or null where the platform can't save one.
	 */
	suspend fun saveDump(fileName: String, text: String): String?
}

/** For platforms without a health store yet. */
object NoHealthStore : HealthStore {
	override suspend fun availability() = HealthStoreAvailability.UNAVAILABLE
	override suspend fun hasPermissions() = false
	override suspend fun write(data: LifeLogData, model: String): HealthWriteSummary =
		throw UnsupportedOperationException("No health store on this platform")

	override suspend fun saveDump(fileName: String, text: String): String? = null
}

/**
 * Asks for the write permissions [HealthStore] needs.
 *
 * @param onResult Called with whether all of them are granted.
 * @return A function that shows the request, or null where the platform has none.
 */
@Composable
expect fun rememberHealthPermissionRequest(onResult: (Boolean) -> Unit): (() -> Unit)?
