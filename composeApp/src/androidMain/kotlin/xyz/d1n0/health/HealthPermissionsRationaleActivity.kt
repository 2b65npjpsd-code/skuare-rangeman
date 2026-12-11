package xyz.d1n0.health

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Health Connect opens this when the user asks why the app wants its permissions. Health Connect
 * requires an app that asks for them to have one.
 */
class HealthPermissionsRationaleActivity : ComponentActivity() {
	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContent {
			MaterialTheme {
				Surface(modifier = Modifier.fillMaxSize()) {
					Column(
						modifier = Modifier.padding(24.dp),
						verticalArrangement = Arrangement.spacedBy(12.dp),
					) {
						Text("Health data from your watch", style = MaterialTheme.typography.headlineSmall)
						Text(
							"Skuare copies the steps, heart rate, sleep and blood oxygen your Casio watch recorded " +
								"into Health Connect, when you tap Import on the Settings screen."
						)
						Text(
							"It only writes. It never reads your health data, and nothing is sent anywhere else: " +
								"Skuare has no internet access."
						)
					}
				}
			}
		}
	}
}
