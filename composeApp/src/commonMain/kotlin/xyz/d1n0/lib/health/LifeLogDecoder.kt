/*
 * Ported from GShockAPI (https://github.com/izivkov/GShockAPI, H5600HealthDecoder.kt,
 * H5600SleepDecoder.kt and H5600BodyDecoder.kt, commit 5fb5c45).
 * Copyright (c) 2023 Ivo Zivkov. Used under the MIT License, see THIRD_PARTY_NOTICES.md.
 */
package xyz.d1n0.lib.health

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Decodes one complete LifeLog transfer of the DW-H5600 family. Pure: bytes in, values out.
 *
 * Stream layout, from GShockAPI's captures of the DW-H5600 and GBD-H2000 (NOT yet confirmed on the
 * GPR-H1000):
 * - Every bulk notification on CONVOY starts with 0x05. Each block (the header, then one block per
 *   announced frame, in announcement order) comes as chunks of 512 data bytes, each followed by a
 *   2-byte checksum. Prefix and checksums are dropped, then every byte is XOR'd with 0xFF.
 * - A 20-byte header: magic `00 0F 00 00 00`, the UTC time (year-2000, month, day, hour, minute),
 *   the day's steps (u16 at 14, valid when bytes 16-17 are 0) and energy (u16 at 18, kcal).
 * - Frames: a tag byte, a 4-byte LE length and a body. A frame is found by searching for its exact
 *   header, using the length announced for it.
 */
object LifeLogDecoder {
	private const val CHECKSUM_BYTES = 2
	private const val CHUNK_BYTES = 512
	private const val HEADER_SIZE = 20
	private const val FRAME_HEADER_SIZE = 5
	private const val RECORD_SIZE = 4
	private val SLOT = 5.minutes
	private val HR_SLOT = 2.minutes
	private val HR_RELIABILITY_STEPS = setOf(0, 25, 50, 75, 100)
	private const val MAX_SLOT_VALUE = 65_500
	private const val ENERGY_SCALE = 128
	private const val MAX_DAY_STEPS = 100_000
	private const val MIN_BPM = 30
	private const val MAX_BPM = 220

	private const val TAG_STEPS = 0x50
	private const val TAG_HEART_RATE = 0x52
	private const val TAG_SLEEP_STAGES = 0x53
	private const val TAG_SPO2 = 0x59
	private const val TAG_NIGHT = 0x5A
	private const val TAG_CLOSED_DAYS = 0x63
	private const val TAG_CURRENT_STATS = 0x65
	private val FRAME_ORDER = intArrayOf(0x65, 0x50, 0x51, 0x52, 0x53, 0x56, 0x57, 0x58, 0x59, 0x5A, 0x5B, 0x5C, 0x63, 0x72)
	private val HEADER_MAGIC = byteArrayOf(0x00, 0x0F, 0x00, 0x00, 0x00)

	private const val CURRENT_HR_MAX = 88
	private const val CURRENT_HR_MIN = 90
	private const val CURRENT_HR_RESTING = 92

	const val CLOSED_DAY_BYTES = 109
	private const val CLOSED_ENERGY_TAG = 0x5D
	private const val CLOSED_ENERGY_AT = 4
	private const val CLOSED_STEPS_TAG = 0x5C
	private const val CLOSED_STEPS_AT = 9
	private const val CLOSED_HEART_RATE_TAG = 0x5E
	private const val CLOSED_HEART_RATE_AT = 99

	const val STAGE_RECORD_BYTES = 2016
	const val NIGHT_RECORD_BYTES = 55
	private const val STAGE_START = 8
	private const val STAGE_PAIRS = 250
	private const val UNUSED_TIME = 0xFFFFFFFEL
	private const val MAX_STAGE_SECONDS = 48L * 3600
	private const val MAX_BREATHING = 80f

	const val SPO2_BYTES = 10

	/**
	 * Decodes a transfer.
	 *
	 * @param notifications CONVOY notifications received during the transfer, as received.
	 * @param announcedLengths frame tag to announced body length, in announcement order.
	 * @param stepGoal the step goal, if read before the transfer.
	 * @return the decoded data, or null when the stream doesn't start with a LifeLog header.
	 */
	fun decode(
		notifications: List<ByteArray>,
		announcedLengths: Map<Int, Int>,
		stepGoal: Int? = null,
	): LifeLogData? {
		val stream = stream(notifications, announcedLengths)
		if (stream.size < HEADER_SIZE || !stream.copyOfRange(0, HEADER_MAGIC.size).contentEquals(HEADER_MAGIC)) return null

		val readAt = runCatching {
			LocalDateTime(2000 + stream.u8(5), stream.u8(6), stream.u8(7), stream.u8(8), stream.u8(9))
				.toInstant(TimeZone.UTC)
		}.getOrNull() ?: return null

		val warnings = mutableListOf<String>()
		val headerSteps = stream.u16le(14)
		val stepsReadable = stream[16] == 0.toByte() && stream[17] == 0.toByte() && headerSteps <= MAX_DAY_STEPS
		if (!stepsReadable) warnings += "The header's step total wasn't recognised"

		val spans = locateFrames(stream, announcedLengths)
		val missing = announcedLengths.keys.filter { it != 0 && it in FRAME_ORDER && it !in spans }
		if (missing.isNotEmpty()) warnings += "Frames announced but not found: ${missing.joinToString { "0x" + it.toString(16) }}"
		val unknown = announcedLengths.keys.filter { it != 0 && it !in FRAME_ORDER }
		if (unknown.isNotEmpty()) warnings += "Frames this decoder doesn't know: ${unknown.joinToString { "0x" + it.toString(16) }}"

		val currentStats = frameBody(stream, spans, TAG_CURRENT_STATS)
		return LifeLogData(
			readAt = readAt,
			todaySteps = if (stepsReadable) headerSteps else null,
			todayEnergyKcal = stream.u16le(18).takeIf { it < 0xFFFE },
			stepGoal = stepGoal,
			stepSlots = stepSlots(frameBody(stream, spans, TAG_STEPS), readAt),
			heartRate = heartRate(frameBody(stream, spans, TAG_HEART_RATE), readAt),
			todayHeartRate = currentStats?.let {
				HeartRateSummary(validBpm(it, CURRENT_HR_MAX), validBpm(it, CURRENT_HR_MIN), validBpm(it, CURRENT_HR_RESTING))
			},
			closedDays = closedDays(frameBody(stream, spans, TAG_CLOSED_DAYS)),
			sleep = sleep(frameBody(stream, spans, TAG_SLEEP_STAGES), frameBody(stream, spans, TAG_NIGHT)),
			spo2 = spo2(frameBody(stream, spans, TAG_SPO2)),
			announcedFrames = announcedLengths.toMap(),
			warnings = warnings,
		)
	}

	/**
	 * Concatenates the bulk payloads, drops their prefix and the chunk checksums, and XORs with 0xFF.
	 * The header block is [HEADER_SIZE] bytes unless announced under index 0, then one block per
	 * other announcement. Whatever is left (a transfer that stopped early) is read as one more block.
	 */
	fun stream(notifications: List<ByteArray>, announcedLengths: Map<Int, Int>): ByteArray {
		val raw = buildList {
			for (n in notifications) if (n.size > 1 && n[0] == LifeLogSync.BULK_PREFIX) for (i in 1 until n.size) add(n[i])
		}
		val out = ArrayList<Byte>(raw.size)
		var pos = 0
		fun take(count: Int) {
			for (i in pos until pos + count) out.add(raw[i])
		}

		val blockLengths = listOf(announcedLengths[0] ?: HEADER_SIZE) + announcedLengths.filterKeys { it != 0 }.values
		for (length in blockLengths) {
			var remaining = length
			while (remaining > 0 && pos < raw.size) {
				val count = minOf(CHUNK_BYTES, remaining, raw.size - pos)
				take(count)
				pos += count + CHECKSUM_BYTES
				remaining -= count
			}
		}
		while (pos < raw.size) {
			val left = raw.size - pos
			val count = if (left > CHUNK_BYTES + CHECKSUM_BYTES) CHUNK_BYTES else maxOf(0, left - CHECKSUM_BYTES)
			take(count)
			pos += count + CHECKSUM_BYTES
		}
		return ByteArray(out.size) { (out[it].toInt() xor 0xFF).toByte() }
	}

	private fun locateFrames(stream: ByteArray, announcedLengths: Map<Int, Int>): Map<Int, IntRange> {
		val starts = linkedMapOf<Int, Int>()
		var searchFrom = HEADER_SIZE
		for (tag in FRAME_ORDER) {
			val length = announcedLengths[tag] ?: continue
			val needle = byteArrayOf(
				tag.toByte(), length.toByte(), (length shr 8).toByte(), (length shr 16).toByte(), (length shr 24).toByte(),
			)
			val start = indexOf(stream, needle, searchFrom)
			if (start >= 0) {
				starts[tag] = start
				searchFrom = start + FRAME_HEADER_SIZE
			}
		}
		val ordered = starts.entries.sortedBy { it.value }
		return ordered.mapIndexed { i, (tag, start) ->
			val end = if (i + 1 < ordered.size) ordered[i + 1].value else stream.size
			tag to (start until end)
		}.toMap()
	}

	private fun frameBody(stream: ByteArray, spans: Map<Int, IntRange>, tag: Int): ByteArray? {
		val span = spans[tag] ?: return null
		val from = span.first + FRAME_HEADER_SIZE
		val to = span.last + 1
		return if (from <= to) stream.copyOfRange(from, to) else null
	}

	private fun records(body: ByteArray?, size: Int): List<ByteArray> =
		if (body == null) emptyList() else (0 until body.size / size).map { body.copyOfRange(it * size, (it + 1) * size) }

	/**
	 * Section 0x50: 4-byte records (u16 steps, u16 flag), newest first. Slot i is taken to start
	 * 5·i minutes before the header time rounded down to 5 minutes. Which edge of the slot the
	 * header time marks is a guess.
	 */
	private fun stepSlots(body: ByteArray?, readAt: Instant): List<StepSlot> {
		val anchor = floorTo(readAt, SLOT)
		return records(body, RECORD_SIZE).mapIndexedNotNull { i, r ->
			val steps = r.u16le(0)
			if (steps > MAX_SLOT_VALUE) return@mapIndexedNotNull null
			val start = anchor - SLOT * i
			val end = minOf(start + SLOT, readAt)
			if (end <= start) null else StepSlot(start, end, steps)
		}.reversed()
	}

	/** Section 0x52: 4-byte records, byte 0 bpm and byte 1 reliability, one per 2 minutes, newest first. */
	private fun heartRate(body: ByteArray?, readAt: Instant): List<HeartRateSample> {
		val first = floorTo(readAt, HR_SLOT)
		return records(body, RECORD_SIZE).mapIndexedNotNull { i, r ->
			val bpm = r.u8(0)
			if (bpm !in MIN_BPM..MAX_BPM) return@mapIndexedNotNull null
			HeartRateSample(first - HR_SLOT * i, bpm, r.u8(1).takeIf { it in HR_RELIABILITY_STEPS })
		}.reversed()
	}

	/** Section 0x63: one [CLOSED_DAY_BYTES] record per closed day. */
	fun closedDays(body: ByteArray?): List<ClosedDay> = records(body, CLOSED_DAY_BYTES).mapNotNull { r ->
		val date = Bcd.date(r, 0) ?: return@mapNotNull null
		fun u32(at: Int) = r.u32le(at).takeIf { it < UNUSED_TIME }
		val hasSteps = r.u8(CLOSED_STEPS_AT) == CLOSED_STEPS_TAG
		val hr = CLOSED_HEART_RATE_AT
		ClosedDay(
			date = date,
			zoneQuarterHours = r[3].toInt().takeIf { it != -1 && it != -2 },
			steps = if (hasSteps) u32(CLOSED_STEPS_AT + 1)?.toInt()?.takeIf { it <= MAX_DAY_STEPS } else null,
			stepGoal = if (hasSteps) u32(CLOSED_STEPS_AT + 5)?.toInt() else null,
			energyKcal = if (r.u8(CLOSED_ENERGY_AT) == CLOSED_ENERGY_TAG) u32(CLOSED_ENERGY_AT + 1)?.let { (it / ENERGY_SCALE).toInt() } else null,
			heartRate = if (r.u8(hr) == CLOSED_HEART_RATE_TAG) {
				HeartRateSummary(validBpm(r, hr + 1), validBpm(r, hr + 3), validBpm(r, hr + 5))
			} else null,
		)
	}.sortedBy { it.date }

	/**
	 * Sections 0x5A (55-byte nights) and 0x53 (2016-byte stage timelines). Stage record i belongs to
	 * night record i, and its seconds count from that night's start. The night's start and end
	 * (hours and minutes at 48 to 51) are UTC on the record's date; an end before the start is on
	 * the next day.
	 */
	fun sleep(stageBody: ByteArray?, nightBody: ByteArray?): List<SleepSession> {
		val nights = records(nightBody, NIGHT_RECORD_BYTES)
		val timelines = records(stageBody, STAGE_RECORD_BYTES)
		return nights.mapIndexedNotNull { i, r ->
			val recordDate = Bcd.date(r, 0) ?: return@mapIndexedNotNull null
			fun u8(at: Int) = Bcd.validU8(r[at])
			fun minutes(at: Int): Int? {
				val h = u8(at) ?: return null
				val m = u8(at + 1) ?: return null
				return if (m < 60) h * 60 + m else null
			}
			fun clock(at: Int): Instant? {
				val h = u8(at) ?: return null
				val m = u8(at + 1) ?: return null
				return if (h < 24 && m < 60) recordDate.atTime(h, m).toInstant(TimeZone.UTC) else null
			}
			val start = clock(48)
			var end = clock(50)
			if (start != null && end != null && end < start) end += 1.days
			val session = SleepSession(
				start = start,
				end = end,
				totalSleepMinutes = minutes(34),
				deepMinutes = minutes(44),
				lightMinutes = minutes(46),
				remMinutes = minutes(42),
				awakeMinutes = u8(40),
				score = u8(30)?.takeIf { it in 1..100 },
				heartRateNight = u8(12)?.takeIf { it in 20..250 },
				heartRateVariability = r.u16le(18).takeIf { it < 0xFE00 },
				breathingRate = r.f32le(22).takeIf { it.isFinite() && it > 0f && it < MAX_BREATHING },
				stages = if (start != null) timelines.getOrNull(i)?.let { stages(it, start) }.orEmpty() else emptyList(),
			)
			session.takeIf { it.start != null || it.totalSleepMinutes != null }
		}.sortedBy { it.start }
	}

	private fun stages(record: ByteArray, start: Instant): List<SleepStageStart> {
		// the BCD time at the head is only a validity mark, no time is taken from it
		Bcd.dateTime(record, 0, withSeconds = true) ?: return emptyList()
		val stages = mutableListOf<SleepStageStart>()
		for (pair in 0 until STAGE_PAIRS) {
			val at = STAGE_START + pair * 8
			if (at + 8 > record.size) break
			val seconds = record.u32le(at)
			if (seconds == UNUSED_TIME) break
			val type = when (record.i32le(at + 4)) {
				-2 -> SleepStageType.AWAKE
				-3 -> SleepStageType.REM
				-5 -> SleepStageType.LIGHT
				-6 -> SleepStageType.DEEP
				else -> null
			}
			if (type == null || seconds > MAX_STAGE_SECONDS) continue
			stages += SleepStageStart(start + seconds.seconds, type)
		}
		return stages.sortedBy { it.start }
	}

	/** Section 0x59: 10-byte records, a BCD time then the percentage at byte 6. The zone is a guess (UTC). */
	fun spo2(body: ByteArray?): List<Spo2Sample> = records(body, SPO2_BYTES).mapNotNull { r ->
		val time = Bcd.dateTime(r, 0) ?: return@mapNotNull null
		val percent = Bcd.validU8(r[6])?.takeIf { it in 50..100 } ?: return@mapNotNull null
		Spo2Sample(time.toInstant(TimeZone.UTC), percent)
	}.sortedBy { it.time }

	private fun validBpm(body: ByteArray, offset: Int): Int? {
		if (body.size < offset + 2) return null
		return body.u16le(offset).takeIf { it in MIN_BPM..MAX_BPM }
	}

	private fun floorTo(time: Instant, step: kotlin.time.Duration): Instant {
		val stepSeconds = step.inWholeSeconds
		val seconds = time.epochSeconds
		return Instant.fromEpochSeconds(seconds - seconds.mod(stepSeconds))
	}

	private fun indexOf(haystack: ByteArray, needle: ByteArray, from: Int): Int {
		for (start in from..haystack.size - needle.size) {
			if (needle.indices.all { haystack[start + it] == needle[it] }) return start
		}
		return -1
	}
}
