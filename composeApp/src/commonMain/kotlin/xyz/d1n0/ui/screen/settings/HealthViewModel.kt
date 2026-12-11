package xyz.d1n0.ui.screen.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import xyz.d1n0.Log
import xyz.d1n0.health.HealthStore
import xyz.d1n0.health.HealthStoreAvailability
import xyz.d1n0.health.HealthWriteSummary
import xyz.d1n0.lib.health.LifeLogData
import xyz.d1n0.lib.health.LifeLogProgress
import xyz.d1n0.lib.health.readLifeLog
import xyz.d1n0.lib.helper.runSuspendCatching
import xyz.d1n0.lib.model.Watch
import kotlin.time.Clock

data class HealthUiState(
	val availability: HealthStoreAvailability? = null,
	val hasPermissions: Boolean = false,
	val isImporting: Boolean = false,
	val progress: LifeLogProgress? = null,
	val data: LifeLogData? = null,
	val written: HealthWriteSummary? = null,
	/** Why the read or the write failed, as the watch or Health Connect said it. */
	val error: String? = null,
	/** Where the raw log of the last read was saved. */
	val dumpLocation: String? = null,
)

/**
 * The health data import of the Rangeman fork: reads the LifeLog from the watch, writes it to the
 * phone's health store and saves the raw transfer for debugging. Only for watches with
 * [xyz.d1n0.lib.model.WatchFeatures.hasLifeLog].
 */
class HealthViewModel : ViewModel(), KoinComponent {
	private val watch: Watch by inject()
	private val store: HealthStore by inject()

	private val _uiState = MutableStateFlow(HealthUiState())
	val uiState: StateFlow<HealthUiState> = _uiState.asStateFlow()

	init {
		refresh()
	}

	fun refresh() {
		viewModelScope.launch {
			val availability = runSuspendCatching { store.availability() }.getOrDefault(HealthStoreAvailability.UNAVAILABLE)
			val granted = availability == HealthStoreAvailability.AVAILABLE &&
				runSuspendCatching { store.hasPermissions() }.getOrDefault(false)
			_uiState.update { it.copy(availability = availability, hasPermissions = granted) }
		}
	}

	/** [appVersion] goes into the raw log's header. */
	fun onPermissionResult(granted: Boolean, appVersion: String) {
		_uiState.update { it.copy(hasPermissions = granted) }
		if (granted) import(appVersion)
	}

	/** [appVersion] goes into the raw log's header. */
	fun import(appVersion: String) {
		if (_uiState.value.isImporting) return
		_uiState.update { it.copy(isImporting = true, error = null, progress = null) }
		viewModelScope.launch {
			val model = watch.advertisedName?.substringAfter("CASIO ")?.trim() ?: "GPR-H1000"
			val startedAt = Clock.System.now()
			val result = runSuspendCatching {
				watch.readLifeLog(
					header = listOf(
						"Skuare Rangeman LifeLog log",
						"app $appVersion",
						"watch ${watch.advertisedName ?: "unknown"}",
						"started $startedAt (UTC)",
						"phone zone ${TimeZone.currentSystemDefault()}",
					),
					onProgress = { progress -> _uiState.update { it.copy(progress = progress) } },
				)
			}
			val read = result.getOrNull()
			var error = read?.error ?: result.exceptionOrNull()?.message
			var written: HealthWriteSummary? = null
			if (read?.data != null) {
				runSuspendCatching { store.write(read.data, model) }
					.onSuccess { written = it }
					.onFailure {
						Log.e(it) { "Health Connect write failed" }
						error = "Health Connect refused the data: ${it.message}"
					}
			}
			val dumpLocation = read?.let { r ->
				val stamp = startedAt.toLocalDateTime(TimeZone.currentSystemDefault()).toString()
					.replace(":", "").replace("-", "").substringBefore(".")
				runSuspendCatching { store.saveDump("lifelog-$stamp.txt", r.dump.toText()) }
					.onFailure { Log.e(it) { "Saving the LifeLog log failed" } }
					.getOrNull()
			}
			_uiState.update {
				it.copy(
					isImporting = false,
					progress = null,
					data = read?.data ?: it.data,
					written = written,
					error = error,
					dumpLocation = dumpLocation,
				)
			}
		}
	}
}
