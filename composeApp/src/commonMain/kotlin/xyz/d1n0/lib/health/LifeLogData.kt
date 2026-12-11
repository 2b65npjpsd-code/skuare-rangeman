package xyz.d1n0.lib.health

import kotlinx.datetime.LocalDate
import kotlin.time.Instant

/**
 * One decoded LifeLog read. Every time is an [Instant]: the watch keeps the LifeLog in UTC.
 * Lists are oldest first.
 */
data class LifeLogData(
	/** The watch's clock when it built the transfer, from the LifeLog header. */
	val readAt: Instant,
	/** Today's steps from the header, null when the header layout wasn't recognised. */
	val todaySteps: Int?,
	/** Today's energy from the header, in kcal. What it counts (active or total) is unknown. */
	val todayEnergyKcal: Int?,
	/** The step goal set on the watch, from request 0x43. */
	val stepGoal: Int?,
	val stepSlots: List<StepSlot>,
	val heartRate: List<HeartRateSample>,
	val todayHeartRate: HeartRateSummary?,
	val closedDays: List<ClosedDay>,
	val sleep: List<SleepSession>,
	val spo2: List<Spo2Sample>,
	/** Frame tag to announced length, as the watch announced them. */
	val announcedFrames: Map<Int, Int>,
	val warnings: List<String>,
)

/** Steps in one 5-minute slot. */
data class StepSlot(val start: Instant, val end: Instant, val steps: Int)

/** One heart rate value, the watch keeps one per 2 minutes. [reliability] is 0..100 in steps of 25. */
data class HeartRateSample(val time: Instant, val bpm: Int, val reliability: Int?)

data class HeartRateSummary(val maxBpm: Int?, val minBpm: Int?, val restingBpm: Int?)

/** A day the watch has closed (section 0x63). */
data class ClosedDay(
	val date: LocalDate,
	/** The phone's UTC offset in quarter hours when the day was recorded, if the watch kept it. */
	val zoneQuarterHours: Int?,
	val steps: Int?,
	val stepGoal: Int?,
	val energyKcal: Int?,
	val heartRate: HeartRateSummary?,
)

enum class SleepStageType { AWAKE, REM, LIGHT, DEEP }

/** A stage that starts at [start] and lasts until the next stage, or the end of the session. */
data class SleepStageStart(val start: Instant, val type: SleepStageType)

/** One night (section 0x5A, with its stage timeline from section 0x53 when there is one). */
data class SleepSession(
	val start: Instant?,
	val end: Instant?,
	val totalSleepMinutes: Int?,
	val deepMinutes: Int?,
	val lightMinutes: Int?,
	val remMinutes: Int?,
	val awakeMinutes: Int?,
	val score: Int?,
	val heartRateNight: Int?,
	val heartRateVariability: Int?,
	val breathingRate: Float?,
	val stages: List<SleepStageStart>,
)

/**
 * One blood oxygen reading. The watch stores a time without a zone; it's read as UTC like the rest
 * of the LifeLog, which is UNCONFIRMED for this section.
 */
data class Spo2Sample(val time: Instant, val percent: Int)
