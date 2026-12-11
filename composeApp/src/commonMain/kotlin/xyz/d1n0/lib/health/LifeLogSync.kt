/*
 * Ported from GShockAPI (https://github.com/izivkov/GShockAPI, H5600LifeLogSync.kt, commit 5fb5c45).
 * Copyright (c) 2023 Ivo Zivkov. Used under the MIT License, see THIRD_PARTY_NOTICES.md.
 */
package xyz.d1n0.lib.health

/**
 * The characteristic a LifeLog message travels on.
 *
 * - [DRSP] is the data request characteristic (26eb0023), written with response.
 * - [CONVOY] is the data transfer characteristic (26eb0024), written without response.
 */
enum class LifeLogChannel { DRSP, CONVOY }

/** A write the transfer must perform, and how long to wait before performing it. */
class LifeLogWrite(
	val channel: LifeLogChannel,
	val data: ByteArray,
	val delayMillis: Long = 0L,
) {
	override fun toString(): String = "$channel ${data.toHexString()}"
}

/**
 * Pure core of the LifeLog (health data) transfer of the DW-H5600 family: given a message, decide
 * which writes follow. No I/O, so the sequence can be unit tested.
 *
 * GShockAPI captured this from the official app on a DW-H5600 and a GBD-H2000. Whether the
 * GPR-H1000 speaks it the same way is NOT confirmed, see research/rangeman-gpr-h1000.md.
 *
 * The order: write START on DRSP, poll on CONVOY until the watch answers `00 00 00` (ready), then
 * three setup writes, echo the first 9-byte `06` reply and write START again on the second. During
 * the transfer, echo each DRSP index announcement, acknowledge each CONVOY bulk fragment (prefix
 * 0x05) and echo END (`04 2E`), or the watch drops the link.
 */
class LifeLogSync {
	private enum class Phase { IDLE, POLLING, SETUP, SETUP_WAIT, TRANSFER, DONE }

	private var phase = Phase.IDLE
	private var sentSecondSetupWrite = false
	private var sixEchoCount = 0

	val isFinished: Boolean get() = phase == Phase.DONE

	/** True until the watch reports ready. */
	val isPolling: Boolean get() = phase == Phase.POLLING

	/** True once the bulk transfer has started. */
	val isTransferring: Boolean get() = phase == Phase.TRANSFER

	/** The writes that open a transfer: START on DRSP, then the first poll. */
	fun start(): List<LifeLogWrite> {
		phase = Phase.POLLING
		return listOf(LifeLogWrite(LifeLogChannel.DRSP, START.copyOf()), poll())
	}

	fun onMessage(channel: LifeLogChannel, data: ByteArray): List<LifeLogWrite> = when (channel) {
		LifeLogChannel.CONVOY -> onConvoy(data)
		LifeLogChannel.DRSP -> onDrsp(data)
	}

	private fun onConvoy(data: ByteArray): List<LifeLogWrite> = when (phase) {
		Phase.POLLING ->
			if (data.contentEquals(READY)) {
				phase = Phase.SETUP
				listOf(convoy(SETUP_FIRST))
			} else {
				// busy, poll again a little later
				listOf(poll(delayMillis = BUSY_RETRY_MILLIS))
			}

		Phase.SETUP ->
			if (data.startsWith(0x04, 0x00)) {
				if (!sentSecondSetupWrite) {
					sentSecondSetupWrite = true
					listOf(convoy(SETUP_SECOND))
				} else {
					phase = Phase.SETUP_WAIT
					listOf(convoy(SETUP_THIRD))
				}
			} else emptyList()

		Phase.SETUP_WAIT ->
			if (data.size == NINE_BYTES && data[0] == 0x06.toByte()) {
				// The second byte varies between sessions: echo the first reply, start on the second.
				sixEchoCount++
				if (sixEchoCount == 1) listOf(convoy(data))
				else {
					phase = Phase.TRANSFER
					listOf(LifeLogWrite(LifeLogChannel.DRSP, START.copyOf()))
				}
			} else emptyList()

		Phase.TRANSFER ->
			if (data.firstOrNull() == BULK_PREFIX) listOf(convoy(ACK_FRAGMENT)) else emptyList()

		Phase.IDLE, Phase.DONE -> emptyList()
	}

	private fun onDrsp(data: ByteArray): List<LifeLogWrite> {
		if (phase != Phase.TRANSFER) return emptyList()
		return when {
			data.startsWith(0x00, 0x2E) || data.startsWith(0x07, 0x2E) ->
				listOf(LifeLogWrite(LifeLogChannel.DRSP, data.copyOf()))

			data.startsWith(0x04, 0x2E) -> {
				phase = Phase.DONE
				// Echo END, without it the watch answers FF 81 2D and drops the link.
				listOf(LifeLogWrite(LifeLogChannel.DRSP, data.copyOf()))
			}

			else -> emptyList()
		}
	}

	companion object {
		const val BUSY_RETRY_MILLIS = 1_000L
		private const val NINE_BYTES = 9
		internal const val BULK_PREFIX: Byte = 0x05

		internal val READY = byteArrayOf(0x00, 0x00, 0x00)
		private val SETUP_FIRST = ByteArray(10).also { it[0] = 0x04 }
		private val SETUP_SECOND = bytesOf(0x04, 0x01, 0x18, 0x00, 0x18, 0x00, 0x00, 0x00, 0xDC, 0x05)
		private val SETUP_THIRD = ByteArray(14).also { it[0] = 0x06 }
		private val ACK_FRAGMENT = ByteArray(15).also { it[0] = 0x07 }

		/** START on DRSP, written before the first poll and again after the second setup reply. */
		val START = bytesOf(0x00, 0x2E, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF)

		internal fun poll(delayMillis: Long = 0L) = LifeLogWrite(LifeLogChannel.CONVOY, READY.copyOf(), delayMillis)

		private fun convoy(data: ByteArray) = LifeLogWrite(LifeLogChannel.CONVOY, data.copyOf())

		/**
		 * Index announcement on DRSP: `00 2E <index> <length, 3 bytes LE>`. Null for anything
		 * else, and for index FF (the echo of START).
		 */
		fun announcement(bytes: ByteArray): Pair<Int, Int>? {
			if (bytes.size < 6 || !bytes.startsWith(0x00, 0x2E)) return null
			if (bytes[2] == 0xFF.toByte()) return null
			val length = bytes.u8(3) or (bytes.u8(4) shl 8) or (bytes.u8(5) shl 16)
			return bytes.u8(2) to length
		}
	}
}
