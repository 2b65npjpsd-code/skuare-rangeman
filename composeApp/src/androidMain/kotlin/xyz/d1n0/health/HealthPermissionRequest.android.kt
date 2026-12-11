package xyz.d1n0.health

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.health.connect.client.PermissionController

@Composable
actual fun rememberHealthPermissionRequest(onResult: (Boolean) -> Unit): (() -> Unit)? {
	val currentOnResult by rememberUpdatedState(onResult)
	val launcher = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
		currentOnResult(granted.containsAll(HealthConnectStore.PERMISSIONS))
	}
	return remember(launcher) { { launcher.launch(HealthConnectStore.PERMISSIONS) } }
}
