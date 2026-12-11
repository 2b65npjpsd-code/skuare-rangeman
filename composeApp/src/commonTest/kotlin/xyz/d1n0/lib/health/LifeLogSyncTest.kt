package xyz.d1n0.lib.health

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LifeLogSyncTest {
	private fun hex(s: String) = s.replace(" ", "").hexToByteArray()

	@Test
	fun followsTheCapturedSequence() {
		val sync = LifeLogSync()
		val start = sync.start()
		assertEquals(listOf(LifeLogChannel.DRSP, LifeLogChannel.CONVOY), start.map { it.channel })
		assertContentEquals(hex("00 2E FF FF FF FF FF"), start[0].data)
		assertContentEquals(hex("00 00 00"), start[1].data)

		// busy, then ready
		val busy = sync.onMessage(LifeLogChannel.CONVOY, hex("00 01"))
		assertEquals(LifeLogSync.BUSY_RETRY_MILLIS, busy.single().delayMillis)
		val first = sync.onMessage(LifeLogChannel.CONVOY, hex("00 00 00")).single()
		assertContentEquals(hex("04 00 00 00 00 00 00 00 00 00"), first.data)

		val second = sync.onMessage(LifeLogChannel.CONVOY, hex("04 00")).single()
		assertContentEquals(hex("04 01 18 00 18 00 00 00 DC 05"), second.data)
		val third = sync.onMessage(LifeLogChannel.CONVOY, hex("04 00")).single()
		assertEquals(14, third.data.size)
		assertEquals(0x06, third.data[0].toInt())

		val sixA = hex("06 12 00 00 00 00 00 00 00")
		assertContentEquals(sixA, sync.onMessage(LifeLogChannel.CONVOY, sixA).single().data)
		val startAgain = sync.onMessage(LifeLogChannel.CONVOY, hex("06 34 00 00 00 00 00 00 00")).single()
		assertEquals(LifeLogChannel.DRSP, startAgain.channel)
		assertTrue(sync.isTransferring)

		val announcement = hex("00 2E 50 11 00 00")
		assertContentEquals(announcement, sync.onMessage(LifeLogChannel.DRSP, announcement).single().data)
		assertEquals(0x50 to 17, LifeLogSync.announcement(announcement))

		val ack = sync.onMessage(LifeLogChannel.CONVOY, hex("05 AA BB")).single()
		assertEquals(15, ack.data.size)
		assertEquals(0x07, ack.data[0].toInt())

		val end = hex("04 2E 00 00")
		assertContentEquals(end, sync.onMessage(LifeLogChannel.DRSP, end).single().data)
		assertTrue(sync.isFinished)
	}

	@Test
	fun startEchoIsNotAnAnnouncement() {
		assertEquals(null, LifeLogSync.announcement(hex("00 2E FF FF FF FF FF")))
	}
}
