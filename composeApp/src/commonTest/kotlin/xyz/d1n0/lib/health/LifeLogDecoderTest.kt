package xyz.d1n0.lib.health

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Builds LifeLog streams by hand, the way GShockAPI's tests do, so the decoder is checked without a
 * watch. Expected values come from the layout, not from the decoder.
 */
class LifeLogDecoderTest {
	private fun le16(value: Int) = byteArrayOf(value.toByte(), (value shr 8).toByte())
	private fun le32(value: Int) =
		byteArrayOf(value.toByte(), (value shr 8).toByte(), (value shr 16).toByte(), (value shr 24).toByte())

	private fun record(value: Int, flag: Int = 0x08F0) = le16(value) + le16(flag)

	private fun frame(tag: Int, body: ByteArray) = byteArrayOf(tag.toByte()) + le32(body.size + 5) + body

	private fun join(parts: List<ByteArray>) = parts.fold(ByteArray(0)) { acc, next -> acc + next }

	/** 2026-10-26 22:18 UTC */
	private fun header(steps: Int, energy: Int, utc: ByteArray = byteArrayOf(26, 10, 26, 22, 18), stepsTail: ByteArray = byteArrayOf(0, 0)) =
		byteArrayOf(0x00, 0x0F, 0x00, 0x00, 0x00) + utc + le32(0) + le16(steps) + stepsTail + le16(energy)

	/** As the watch sends them: 512-byte chunks with a 2-byte checksum, XOR 0xFF, 18-byte 0x05 notifications. */
	private fun notifications(vararg blocks: ByteArray): List<ByteArray> =
		blocks.flatMap { block ->
			block.toList().chunked(512).flatMap { chunk -> chunk.map { (it.toInt() xor 0xFF).toByte() } + listOf<Byte>(0, 0) }
		}.chunked(18).map { byteArrayOf(0x05) + it.toByteArray() }

	private fun utc(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0) = LocalDateTime(y, mo, d, h, mi, s).toInstant(TimeZone.UTC)

	private fun bcd(v: Int) = ((v / 10) shl 4 or (v % 10)).toByte()

	@Test
	fun decodesHeaderAndStepSlots() {
		val steps = frame(0x50, join(listOf(record(10), record(20), record(30), record(0xFFFF))))
		val data = LifeLogDecoder.decode(notifications(header(624, 1263), steps), mapOf(0x50 to steps.size), stepGoal = 8000)

		assertNotNull(data)
		assertEquals(utc(2026, 10, 26, 22, 18), data.readAt)
		assertEquals(624, data.todaySteps)
		assertEquals(1263, data.todayEnergyKcal)
		assertEquals(8000, data.stepGoal)
		// newest first on the watch, oldest first here; the no-data slot is dropped
		assertEquals(listOf(30, 20, 10), data.stepSlots.map { it.steps })
		// slot 0 starts at 22:15 (22:18 rounded down to 5 minutes) and is cut at the read time
		val newest = data.stepSlots.last()
		assertEquals(utc(2026, 10, 26, 22, 15), newest.start)
		assertEquals(utc(2026, 10, 26, 22, 18), newest.end)
		assertEquals(utc(2026, 10, 26, 22, 5), data.stepSlots.first().start)
		assertEquals(5.minutes, data.stepSlots.first().end - data.stepSlots.first().start)
	}

	@Test
	fun unknownHeaderStepsAreNull() {
		val data = LifeLogDecoder.decode(notifications(header(624, 0, stepsTail = byteArrayOf(1, 0))), emptyMap())
		assertNotNull(data)
		assertNull(data.todaySteps)
	}

	@Test
	fun rejectsAStreamWithoutHeader() {
		assertNull(LifeLogDecoder.decode(notifications(ByteArray(40) { 0x11 }), emptyMap()))
	}

	@Test
	fun heartRateSlotsAreTwoMinutesApart() {
		// bpm 70 reliability 100, bpm 10 (out of range), bpm 80 reliability 254 (none)
		val body = join(listOf(byteArrayOf(70, 100, 0, 0), byteArrayOf(10, 100, 0, 0), byteArrayOf(80, 254.toByte(), 0, 0)))
		val hr = frame(0x52, body)
		val data = LifeLogDecoder.decode(notifications(header(0, 0), hr), mapOf(0x52 to hr.size))!!

		assertEquals(2, data.heartRate.size)
		// 22:18 is on a 2-minute boundary: record 0 at 22:18, record 2 at 22:14
		assertEquals(HeartRateSample(utc(2026, 10, 26, 22, 14), 80, null), data.heartRate[0])
		assertEquals(HeartRateSample(utc(2026, 10, 26, 22, 18), 70, 100), data.heartRate[1])
	}

	@Test
	fun findsFramesInAnnouncementOrderAcrossChunks() {
		// more than 512 bytes of steps so a checksum falls inside the frame
		val steps = frame(0x50, join(List(200) { record(1) }))
		val hr = frame(0x52, join(List(10) { byteArrayOf(60, 50, 0, 0) }))
		val data = LifeLogDecoder.decode(
			notifications(header(200, 0), steps, hr),
			linkedMapOf(0x50 to steps.size, 0x52 to hr.size),
		)!!
		assertEquals(200, data.stepSlots.size)
		assertEquals(10, data.heartRate.size)
		assertEquals(emptyList(), data.warnings)
	}

	@Test
	fun decodesClosedDays() {
		val r = ByteArray(LifeLogDecoder.CLOSED_DAY_BYTES) { 0xFF.toByte() }
		r[0] = bcd(26); r[1] = bcd(10); r[2] = bcd(25); r[3] = 22 // +05:30 is 22 quarter hours
		r[4] = 0x5D; le32(2000 * 128).copyInto(r, 5)
		r[9] = 0x5C; le32(9876).copyInto(r, 10); le32(8000).copyInto(r, 14)
		r[99] = 0x5E; le16(150).copyInto(r, 100); le16(48).copyInto(r, 102); le16(55).copyInto(r, 104)
		val closed = frame(0x63, r)
		val data = LifeLogDecoder.decode(notifications(header(0, 0), closed), mapOf(0x63 to closed.size))!!

		val day = data.closedDays.single()
		assertEquals(LocalDate(2026, 10, 25), day.date)
		assertEquals(22, day.zoneQuarterHours)
		assertEquals(9876, day.steps)
		assertEquals(8000, day.stepGoal)
		assertEquals(2000, day.energyKcal)
		assertEquals(HeartRateSummary(150, 48, 55), day.heartRate)
	}

	@Test
	fun decodesASleepNightWithStages() {
		val night = ByteArray(LifeLogDecoder.NIGHT_RECORD_BYTES) { 0xFF.toByte() }
		night[0] = bcd(26); night[1] = bcd(10); night[2] = bcd(25)
		night[30] = 82 // score
		night[34] = 7; night[35] = 5 // 7 h 5 min asleep
		night[48] = 18; night[49] = 30 // fell asleep 18:30 UTC
		night[50] = 1; night[51] = 45 // woke 01:45 UTC, the next day
		val stages = ByteArray(LifeLogDecoder.STAGE_RECORD_BYTES) { 0xFF.toByte() }
		byteArrayOf(bcd(26), bcd(10), bcd(25), bcd(18), bcd(30), bcd(0)).copyInto(stages, 0)
		var at = 8
		for ((seconds, stage) in listOf(0 to -5, 1800 to -6, 7200 to -3, 25000 to -2)) {
			le32(seconds).copyInto(stages, at); le32(stage).copyInto(stages, at + 4); at += 8
		}
		le32(0xFFFFFFFE.toInt()).copyInto(stages, at)
		val s = frame(0x53, stages)
		val n = frame(0x5A, night)
		val data = LifeLogDecoder.decode(notifications(header(0, 0), s, n), linkedMapOf(0x53 to s.size, 0x5A to n.size))!!

		val session = data.sleep.single()
		assertEquals(utc(2026, 10, 25, 18, 30), session.start)
		assertEquals(utc(2026, 10, 26, 1, 45), session.end)
		assertEquals(425, session.totalSleepMinutes)
		assertEquals(82, session.score)
		assertEquals(
			listOf(SleepStageType.LIGHT, SleepStageType.DEEP, SleepStageType.REM, SleepStageType.AWAKE),
			session.stages.map { it.type },
		)
		assertEquals(utc(2026, 10, 25, 18, 30) + 1800.seconds, session.stages[1].start)
	}

	@Test
	fun decodesSpo2AsUtc() {
		val r = byteArrayOf(bcd(26), bcd(10), bcd(26), bcd(3), bcd(15), 0, 97, 0, 0, 0)
		val bad = byteArrayOf(bcd(26), bcd(10), bcd(26), bcd(3), bcd(20), 0, 30, 0, 0, 0)
		val f = frame(0x59, r + bad)
		val data = LifeLogDecoder.decode(notifications(header(0, 0), f), mapOf(0x59 to f.size))!!
		assertEquals(listOf(Spo2Sample(utc(2026, 10, 26, 3, 15), 97)), data.spo2)
	}
}
