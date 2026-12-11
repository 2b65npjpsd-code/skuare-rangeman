package xyz.d1n0.lib.model

import xyz.d1n0.lib.constant.OpCode
import xyz.d1n0.lib.helper.requireOpCode
import kotlin.experimental.or

/**
 * @property hasFifthSlot Whether alarm B holds a fifth alarm (the snooze alarm on most watches).
 *           False on 4-alarm watches, e.g. the GPR-H1000, whose alarm B is assumed to hold only
 *           alarms 2 to 4 (13 bytes, as GShockAPI writes for its 4-alarm models). UNCONFIRMED by a
 *           capture: a 17-byte reply from such a watch is kept as it is, fifth slot included.
 */
data class AlarmsSettings(
	val hourlySignal: HourlySignal? = null,
	val alarms: List<Alarm?> = List(4) { null },
	val snoozeAlarm: Alarm? = null,
	val hasFifthSlot: Boolean = true,
) {
	private val allAlarms: List<Alarm>
		get() = listOfNotNull(
			*alarms.toTypedArray(),
			snoozeAlarm
		)

	val isInitialized: Boolean get() = hourlySignal != null && allAlarms.size == if (hasFifthSlot) 5 else 4

	fun parseAlarmAPacket(packet: ByteArray): AlarmsSettings {
		packet.requireOpCode(OpCode.ALARM_A, "Alarm A")
		require(packet.size == 5) {
			"Alarm A packet must be exactly 5 bytes long, e.g. 15 C0 00 0C 1E"
		}
		return this.copy(
			hourlySignal = HourlySignal.fromByte(packet[1]),
			alarms = alarms.toMutableList()
				.also { it[0] = Alarm.fromBytes(packet.sliceArray(1..packet.lastIndex)) })
	}

	fun parseAlarmBPacket(packet: ByteArray): AlarmsSettings {
		packet.requireOpCode(OpCode.ALARM_B, "Alarm B")
		require(packet.size == 17 || packet.size == FOUR_ALARM_B_SIZE) {
			"Alarm B packet must be 17 bytes long, e.g. 16 00 00 01 1E 00 00 0E 0F 00 00 0F 2D 40 00 17 3B, " +
				"or $FOUR_ALARM_B_SIZE on 4-alarm watches"
		}
		if (packet.size == FOUR_ALARM_B_SIZE) return this.copy(
			alarms = alarms.toMutableList()
				.also { it[1] = Alarm.fromBytes(packet.sliceArray(1..4)) }
				.also { it[2] = Alarm.fromBytes(packet.sliceArray(5..8)) }
				.also { it[3] = Alarm.fromBytes(packet.sliceArray(9..12)) },
			snoozeAlarm = null,
			hasFifthSlot = false,
		)
		return this.copy(
			hasFifthSlot = true,
			alarms = alarms.toMutableList()
				.also { it[1] = Alarm.fromBytes(packet.sliceArray(1..4)) }
				.also { it[2] = Alarm.fromBytes(packet.sliceArray(5..8)) }
				.also { it[3] = Alarm.fromBytes(packet.sliceArray(9..12)) },
			snoozeAlarm = Alarm.fromBytes(packet.sliceArray(13..packet.lastIndex))
		)
	}

	val alarmAPacket: ByteArray
		get() {
			val signal = requireNotNull(hourlySignal) { "HourlySignal must be initialized" }
			val firstAlarm =
				requireNotNull(alarms.first()) { "Alarm at position 0 must be initialized" }
			val alarmBytes = firstAlarm.bytes.apply {
				this[0] = this[0] or signal.byte
			}
			return byteArrayOf(
				OpCode.ALARM_A.byte,
				*alarmBytes,
			)
		}

	val alarmBPacket: ByteArray
		get() {
			val alarmList = if (hasFifthSlot) listOf<Alarm?>(
				*alarms.drop(1).toTypedArray(),
				snoozeAlarm,
			) else alarms.drop(1)
			return alarmList.mapIndexed { index, alarm ->
				requireNotNull(alarm) {
					if (hasFifthSlot && index == alarmList.lastIndex) "SnoozeAlarm must be initialized"
					else "Alarm at position ${index + 1} must be initialized"
				}
			}
				.fold(byteArrayOf(OpCode.ALARM_B.byte)) { acc, alarm -> acc + alarm.bytes }
		}

	companion object {
		/** Alarm B of a 4-alarm watch: opcode and alarms 2 to 4, see [hasFifthSlot]. */
		const val FOUR_ALARM_B_SIZE = 13
	}
}
