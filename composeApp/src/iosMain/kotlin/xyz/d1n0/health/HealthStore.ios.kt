package xyz.d1n0.health

import androidx.compose.runtime.Composable

// HealthKit isn't wired up, the LifeLog import is Android only for now
@Composable
actual fun rememberHealthPermissionRequest(onResult: (Boolean) -> Unit): (() -> Unit)? = null
