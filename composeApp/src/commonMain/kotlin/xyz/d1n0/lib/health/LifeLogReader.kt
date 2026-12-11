/*
 * The transfer sequence is ported from GShockAPI (https://github.com/izivkov/GShockAPI,
 * H5600HealthIO.kt, commit 5fb5c45). Copyright (c) 2023 Ivo Zivkov. Used under the MIT License,
 * see THIRD_PARTY_NOTICES.md.
 */
package xyz.d1n0.lib.health

import co.touchlab.kermit.Logger
import com.juul.kable.State
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import xyz.d1n0.lib.constant.OpCode
import xyz.d1n0.lib.helper.runSuspendCatching
import xyz.d1n0.lib.model.Watch
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val log = Logger.withTag("LifeLog")

/** Where a LifeLog read is, for the UI. */
sealed interface LifeLogProgress {
	data object WaitingForWatchSetup : LifeLogProgress
	data object ReadingSettings : LifeLogProgress
	data class WaitingForReady(val attempt: Int, val polls: Int) : LifeLogProgress
	data class Receiving(val attempt: Int, val notifications: Int) : LifeLogProgress
	data object Decoding : LifeLogProgress
}

/**
 * The result of [readLifeLog]. [dump] always holds the raw traffic, so a failed read can still be
 * shared for debugging.
 */
class LifeLogReadResult(
	val data: LifeLogData?,
	val dump: LifeLogDump,
	val error: String?,
	val completed: Boolean,
)

/** Every message of a LifeLog read in order, as text that can be saved and shared. */
class LifeLogDump(private val header: List<String>) {
	private val started = TimeSource.Monotonic.markNow()
	private val lines = mutableListOf<String>()

	fun incoming(channel: String, data: ByteArray) = add("<- $channel ${data.toHexString()}")
	fun outgoing(channel: String, data: ByteArray) = add("-> $channel ${data.toHexString()}")
	fun note(text: String) = add("## $text")

	private fun add(line: String) {
		lines += "+${started.elapsedNow().inWholeMilliseconds}ms $line"
	}

	fun toText(): String = (header.map { "# $it" } + lines).joinToString("\n", postfix = "\n")
}

private const val MAX_ATTEMPTS = 3
private val WATCH_SETUP_WAIT = 20.seconds
private val READY_WAIT = 60.seconds
private val OVERALL_TIMEOUT = 180.seconds
private val TRANSFER_SILENCE = 20.seconds
private val POLL_INTERVAL = 1.seconds
private val SUBSCRIBE_TIMEOUT = 10.seconds

/**
 * Reads the LifeLog (steps, heart rate, sleep, blood oxygen) from a DW-H5600 family watch, as
 * GShockAPI does. Assumed to work on the GPR-H1000, which is NOT confirmed.
 *
 * Waits up to 20 s for the watch's `47 01` (its setup is done), then goes on anyway with a note
 * in the dump, since it's not known whether the GPR-H1000 sends it. Reads the step goal (0x43) and
 * the watch condition (0x28), then runs up to 3 attempts of the transfer, see [LifeLogSync].
 */
suspend fun Watch.readLifeLog(
	header: List<String> = emptyList(),
	onProgress: (LifeLogProgress) -> Unit = {},
): LifeLogReadResult {
	val dump = LifeLogDump(header)
	if (isDemo) return LifeLogReadResult(null, dump, "The demo watch has no health data", completed = false)

	onProgress(LifeLogProgress.WaitingForWatchSetup)
	if (!watchSetupDone.value) {
		val done = withTimeoutOrNull(WATCH_SETUP_WAIT) { watchSetupDone.first { it } } != null
		dump.note(if (done) "47 01 received" else "no 47 01 within ${WATCH_SETUP_WAIT.inWholeSeconds} s, going on anyway")
	} else dump.note("47 01 received before the read")

	onProgress(LifeLogProgress.ReadingSettings)
	val stepGoal = runSuspendCatching { query(OpCode.STEP_GOAL) }
		.onSuccess { dump.incoming("IO", it) }
		.onFailure { dump.note("no reply to 0x43 (step goal): ${it.message}") }
		.getOrNull()
		?.takeIf { it.size >= 3 }
		?.let { it.u16le(1) }
	runSuspendCatching { query(OpCode.WATCH_CONDITION) }
		.onSuccess { dump.incoming("IO", it) }
		.onFailure { dump.note("no reply to 0x28 (watch condition): ${it.message}") }

	var lastError: String? = null
	for (attempt in 1..MAX_ATTEMPTS) {
		if (state.value !is State.Connected) {
			lastError = "The watch disconnected during the read"
			break
		}
		dump.note("attempt $attempt")
		val outcome = runSuspendCatching { transferOnce(attempt, dump, onProgress) }
			.getOrElse { Attempt.Failed(it.message ?: it::class.simpleName ?: "error") }
		when (outcome) {
			is Attempt.Done -> {
				onProgress(LifeLogProgress.Decoding)
				val data = LifeLogDecoder.decode(outcome.notifications, outcome.announcements, stepGoal)
				val error = when {
					data == null -> "The data didn't start with a LifeLog header, it may be a different format"
					!outcome.completed -> "The transfer stopped before the end, some data may be missing"
					else -> null
				}
				dump.note("decoded: ${if (data == null) "no header" else "ok"}, announcements ${outcome.announcements}")
				return LifeLogReadResult(data, dump, error, outcome.completed)
			}
			is Attempt.NotReady -> lastError = "The watch never said it was ready to send"
			is Attempt.Failed -> lastError = outcome.reason
		}
		dump.note("attempt $attempt failed: $lastError")
		log.w { "LifeLog attempt $attempt failed: $lastError" }
	}
	return LifeLogReadResult(null, dump, lastError ?: "The read failed", completed = false)
}

private sealed interface Attempt {
	class Done(val notifications: List<ByteArray>, val announcements: Map<Int, Int>, val completed: Boolean) : Attempt
	data object NotReady : Attempt
	class Failed(val reason: String) : Attempt
}

private suspend fun Watch.transferOnce(
	attempt: Int,
	dump: LifeLogDump,
	onProgress: (LifeLogProgress) -> Unit,
): Attempt = coroutineScope {
	val inbox = Channel<Pair<LifeLogChannel, ByteArray>>(Channel.UNLIMITED)
	val drspReady = CompletableDeferred<Unit>()
	val convoyReady = CompletableDeferred<Unit>()
	val observers = listOf(
		launch { dataResponses { drspReady.complete(Unit) }.collect { inbox.send(LifeLogChannel.DRSP to it) } },
		launch { convoyData { convoyReady.complete(Unit) }.collect { inbox.send(LifeLogChannel.CONVOY to it) } },
	)
	try {
		withTimeout(SUBSCRIBE_TIMEOUT) {
			drspReady.await()
			convoyReady.await()
		}

		val sync = LifeLogSync()
		val notifications = mutableListOf<ByteArray>()
		val announcements = linkedMapOf<Int, Int>()
		val started = TimeSource.Monotonic.markNow()
		var lastMessage = TimeSource.Monotonic.markNow()
		var nextPoll = TimeSource.Monotonic.markNow() + POLL_INTERVAL
		var polls = 1

		suspend fun send(write: LifeLogWrite) {
			dump.outgoing(write.channel.name, write.data)
			when (write.channel) {
				LifeLogChannel.DRSP -> writeDataRequest(write.data)
				LifeLogChannel.CONVOY -> writeConvoy(write.data)
			}
		}

		for (write in sync.start()) send(write)
		onProgress(LifeLogProgress.WaitingForReady(attempt, polls))

		while (!sync.isFinished) {
			if (started.elapsedNow() > OVERALL_TIMEOUT) break
			if (state.value !is State.Connected) return@coroutineScope Attempt.Failed("The watch disconnected during the read")
			val message = withTimeoutOrNull(POLL_INTERVAL) { inbox.receive() }
			if (message == null) {
				when {
					sync.isPolling && started.elapsedNow() > READY_WAIT -> return@coroutineScope Attempt.NotReady
					sync.isPolling && nextPoll.hasPassedNow() -> {
						// a silent watch is still preparing, poll again
						polls++
						send(LifeLogSync.poll())
						nextPoll = TimeSource.Monotonic.markNow() + POLL_INTERVAL
						onProgress(LifeLogProgress.WaitingForReady(attempt, polls))
					}
					!sync.isPolling && lastMessage.elapsedNow() > TRANSFER_SILENCE -> break
				}
				continue
			}
			lastMessage = TimeSource.Monotonic.markNow()
			val (channel, data) = message
			dump.incoming(channel.name, data)
			when (channel) {
				LifeLogChannel.CONVOY -> if (sync.isTransferring) {
					notifications += data
					if (notifications.size % 20 == 0) onProgress(LifeLogProgress.Receiving(attempt, notifications.size))
				}
				LifeLogChannel.DRSP -> if (sync.isTransferring) {
					LifeLogSync.announcement(data)?.let { (index, length) -> announcements[index] = length }
				}
			}
			val writes = sync.onMessage(channel, data)
			for (write in writes) {
				if (write.delayMillis > 0) {
					// a busy reply: poll again once the interval has passed, not twice
					polls++
					delay(write.delayMillis.milliseconds)
					nextPoll = TimeSource.Monotonic.markNow() + POLL_INTERVAL
					onProgress(LifeLogProgress.WaitingForReady(attempt, polls))
				}
				send(write)
			}
			if (sync.isTransferring && notifications.isEmpty()) onProgress(LifeLogProgress.Receiving(attempt, 0))
		}
		if (sync.isPolling) return@coroutineScope Attempt.NotReady
		Attempt.Done(notifications.toList(), announcements.toMap(), completed = sync.isFinished)
	} finally {
		observers.forEach { it.cancel() }
		inbox.close()
	}
}
