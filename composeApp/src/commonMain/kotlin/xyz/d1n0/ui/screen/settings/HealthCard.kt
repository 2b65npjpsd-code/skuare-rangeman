package xyz.d1n0.ui.screen.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.stringResource
import xyz.d1n0.health.HealthStoreAvailability
import xyz.d1n0.health.rememberHealthPermissionRequest
import xyz.d1n0.lib.health.LifeLogProgress
import xyz.d1n0.resources.*
import xyz.d1n0.ui.component.CardView
import xyz.d1n0.ui.component.ErrorText
import xyz.d1n0.ui.component.appVersion

/** The Rangeman fork's health data import, see [HealthViewModel]. */
@Composable
fun HealthCard(viewModel: HealthViewModel, enabled: Boolean) {
	val state by viewModel.uiState.collectAsStateWithLifecycle()
	val version = appVersion()
	val requestPermissions = rememberHealthPermissionRequest { viewModel.onPermissionResult(it, version) }

	CardView(
		modifier = Modifier.fillMaxWidth(),
		title = { Text(stringResource(Res.string.health_title)) },
	) {
		Column(
			modifier = Modifier.fillMaxWidth(),
			verticalArrangement = Arrangement.spacedBy(8.dp),
		) {
			Text(stringResource(Res.string.health_description), style = MaterialTheme.typography.bodySmall)
			when (state.availability) {
				HealthStoreAvailability.UNAVAILABLE -> ErrorText(stringResource(Res.string.health_unavailable))
				HealthStoreAvailability.NEEDS_UPDATE -> ErrorText(stringResource(Res.string.health_needs_update))
				else -> {}
			}
			OutlinedButton(
				onClick = {
					if (state.hasPermissions || requestPermissions == null) viewModel.import(version)
					else requestPermissions()
				},
				enabled = enabled && state.isImporting == false &&
					state.availability == HealthStoreAvailability.AVAILABLE,
				modifier = Modifier.fillMaxWidth(),
			) {
				Text(
					stringResource(
						if (state.hasPermissions) Res.string.health_import else Res.string.health_grant_and_import
					)
				)
			}
			state.progress?.let { progress ->
				Text(
					when (progress) {
						LifeLogProgress.WaitingForWatchSetup -> stringResource(Res.string.health_waiting_for_watch)
						LifeLogProgress.ReadingSettings -> stringResource(Res.string.health_reading_settings)
						is LifeLogProgress.WaitingForReady ->
							stringResource(Res.string.health_waiting_for_ready, progress.attempt, progress.polls)
						is LifeLogProgress.Receiving ->
							stringResource(Res.string.health_receiving, progress.attempt, progress.notifications)
						LifeLogProgress.Decoding -> stringResource(Res.string.health_decoding)
					},
					style = MaterialTheme.typography.bodySmall,
				)
			}
			state.data?.let { data ->
				Text(
					stringResource(
						Res.string.health_read_summary,
						data.readAt.toLocalDateTime(TimeZone.currentSystemDefault()).toString().replace('T', ' '),
						data.todaySteps?.toString() ?: stringResource(Res.string.health_unknown),
						data.heartRate.size,
						data.sleep.size,
						data.spo2.size,
					),
					style = MaterialTheme.typography.bodySmall,
				)
			}
			state.written?.let { w ->
				Text(
					stringResource(
						Res.string.health_written_summary,
						w.stepRecords, w.dayStepTotals, w.heartRateRecords, w.sleepSessions, w.spo2Records,
					),
					style = MaterialTheme.typography.bodySmall,
				)
			}
			// the watch's or Health Connect's own words, not translated
			state.error?.let { ErrorText(it) }
			state.dumpLocation?.let {
				Text(stringResource(Res.string.health_dump_saved, it), style = MaterialTheme.typography.bodySmall)
			}
		}
	}
}
