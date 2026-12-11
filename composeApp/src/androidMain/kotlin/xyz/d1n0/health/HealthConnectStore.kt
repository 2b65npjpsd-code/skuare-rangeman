package xyz.d1n0.health

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Percentage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import xyz.d1n0.lib.health.ClosedDay
import xyz.d1n0.lib.health.LifeLogData
import xyz.d1n0.lib.health.SleepSession
import xyz.d1n0.lib.health.SleepStageType
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.time.Instant as KInstant

/**
 * Writes the LifeLog to Health Connect.
 *
 * Every record has a client record id made of its kind and start time, and the read's time as its
 * version, so importing the same data again replaces the earlier records rather than adding to them.
 */
class HealthConnectStore(private val context: Context) : HealthStore {
	private val client by lazy { HealthConnectClient.getOrCreate(context) }

	override suspend fun availability(): HealthStoreAvailability =
		when (HealthConnectClient.getSdkStatus(context)) {
			HealthConnectClient.SDK_AVAILABLE -> HealthStoreAvailability.AVAILABLE
			HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> HealthStoreAvailability.NEEDS_UPDATE
			else -> HealthStoreAvailability.UNAVAILABLE
		}

	override suspend fun hasPermissions(): Boolean =
		client.permissionController.getGrantedPermissions().containsAll(PERMISSIONS)

	override suspend fun write(data: LifeLogData, model: String): HealthWriteSummary {
		val device = Device(manufacturer = "Casio", model = model, type = Device.TYPE_WATCH)
		val version = data.readAt.toEpochMilliseconds()
		fun metadata(id: String) = Metadata.autoRecorded(device = device, clientRecordId = "skuare-$id", clientRecordVersion = version)

		val steps = data.stepSlots.filter { it.steps > 0 }.map { slot ->
			StepsRecord(
				startTime = slot.start.toJava(),
				startZoneOffset = offsetAt(slot.start),
				endTime = slot.end.toJava(),
				endZoneOffset = offsetAt(slot.end),
				count = slot.steps.toLong(),
				metadata = metadata("steps-${slot.start.epochSeconds}"),
			)
		}

		val dayTotals = data.closedDays.mapNotNull { day -> dayTotal(day, data, ::metadata) }

		// one record per hour, so a later import with more samples replaces it whole
		val heartRate = data.heartRate.groupBy { it.time.epochSeconds / 3600 }.map { (hour, samples) ->
			val start = KInstant.fromEpochSeconds(hour * 3600)
			val end = KInstant.fromEpochSeconds((hour + 1) * 3600)
			HeartRateRecord(
				startTime = start.toJava(),
				startZoneOffset = offsetAt(start),
				endTime = end.toJava(),
				endZoneOffset = offsetAt(end),
				samples = samples.map { HeartRateRecord.Sample(time = it.time.toJava(), beatsPerMinute = it.bpm.toLong()) },
				metadata = metadata("hr-$hour"),
			)
		}

		val sleep = data.sleep.mapNotNull { sleepRecord(it, ::metadata) }

		val spo2 = data.spo2.map {
			OxygenSaturationRecord(
				time = it.time.toJava(),
				zoneOffset = offsetAt(it.time),
				percentage = Percentage(it.percent.toDouble()),
				metadata = metadata("spo2-${it.time.epochSeconds}"),
			)
		}

		val records: List<Record> = steps + dayTotals + heartRate + sleep + spo2
		// Health Connect takes up to 1000 records per call
		records.chunked(500).forEach { client.insertRecords(it) }
		return HealthWriteSummary(
			stepRecords = steps.size,
			dayStepTotals = dayTotals.size,
			heartRateRecords = heartRate.size,
			sleepSessions = sleep.size,
			spo2Records = spo2.size,
		)
	}

	/**
	 * A closed day's step total, only for days the 5-minute slots don't reach, so steps aren't
	 * counted twice. The day runs midnight to midnight in the offset the watch kept for it.
	 */
	private fun dayTotal(day: ClosedDay, data: LifeLogData, metadata: (String) -> Metadata): StepsRecord? {
		val steps = day.steps?.takeIf { it > 0 } ?: return null
		val date = LocalDate.parse(day.date.toString())
		val offset = day.zoneQuarterHours?.let { ZoneOffset.ofTotalSeconds(it * 15 * 60) }
			?: ZoneId.systemDefault().rules.getOffset(date.atStartOfDay())
		val start = date.atStartOfDay().toInstant(offset)
		val end = date.plusDays(1).atStartOfDay().toInstant(offset)
		val covered = data.stepSlots.any { it.start.toJava() < end && it.end.toJava() > start }
		if (covered) return null
		return StepsRecord(
			startTime = start,
			startZoneOffset = offset,
			endTime = end,
			endZoneOffset = offset,
			count = steps.toLong(),
			metadata = metadata("steps-day-$date"),
		)
	}

	private fun sleepRecord(session: SleepSession, metadata: (String) -> Metadata): SleepSessionRecord? {
		val start = session.start ?: return null
		val end = session.end?.takeIf { it > start } ?: return null
		val inside = session.stages.filter { it.start >= start && it.start < end }
		val stages = (inside.zipWithNext { a, b -> a to b.start } + inside.takeLast(1).map { it to end })
			.filter { (stage, until) -> until > stage.start }
			.map { (stage, until) ->
				SleepSessionRecord.Stage(
					startTime = stage.start.toJava(),
					endTime = until.toJava(),
					stage = when (stage.type) {
						SleepStageType.AWAKE -> SleepSessionRecord.STAGE_TYPE_AWAKE
						SleepStageType.REM -> SleepSessionRecord.STAGE_TYPE_REM
						SleepStageType.LIGHT -> SleepSessionRecord.STAGE_TYPE_LIGHT
						SleepStageType.DEEP -> SleepSessionRecord.STAGE_TYPE_DEEP
					},
				)
			}
		return SleepSessionRecord(
			startTime = start.toJava(),
			startZoneOffset = offsetAt(start),
			endTime = end.toJava(),
			endZoneOffset = offsetAt(end),
			stages = stages,
			metadata = metadata("sleep-${start.epochSeconds}"),
		)
	}

	override suspend fun saveDump(fileName: String, text: String): String = withContext(Dispatchers.IO) {
		val folder = "${Environment.DIRECTORY_DOWNLOADS}/Skuare-Rangeman"
		val values = ContentValues().apply {
			put(MediaStore.Downloads.DISPLAY_NAME, fileName)
			put(MediaStore.Downloads.MIME_TYPE, "text/plain")
			put(MediaStore.Downloads.RELATIVE_PATH, folder)
		}
		val resolver = context.contentResolver
		val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
			?: error("Couldn't create $fileName in Downloads")
		resolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } ?: error("Couldn't write $fileName")
		"$folder/$fileName"
	}

	companion object {
		val PERMISSIONS = setOf(
			HealthPermission.getWritePermission(StepsRecord::class),
			HealthPermission.getWritePermission(HeartRateRecord::class),
			HealthPermission.getWritePermission(SleepSessionRecord::class),
			HealthPermission.getWritePermission(OxygenSaturationRecord::class),
		)

		private fun KInstant.toJava(): java.time.Instant = java.time.Instant.ofEpochMilli(toEpochMilliseconds())

		private fun offsetAt(time: KInstant): ZoneOffset = ZoneId.systemDefault().rules.getOffset(time.toJava())
	}
}
