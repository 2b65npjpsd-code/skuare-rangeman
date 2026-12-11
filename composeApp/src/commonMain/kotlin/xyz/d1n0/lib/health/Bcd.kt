/*
 * Ported from GShockAPI (https://github.com/izivkov/GShockAPI, H5600SleepDecoder.kt, commit 5fb5c45).
 * Copyright (c) 2023 Ivo Zivkov. Used under the MIT License, see THIRD_PARTY_NOTICES.md.
 */
package xyz.d1n0.lib.health

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/** Binary-coded decimal bytes of the LifeLog and its "all ones" no-data marks. */
internal object Bcd {
	/** One BCD byte as 0..99, or null for a no-data mark or a byte with a digit above 9. */
	fun byte(value: Byte): Int? {
		val v = value.toInt() and 0xFF
		val high = v shr 4
		val low = v and 0x0F
		return if (high > 9 || low > 9) null else high * 10 + low
	}

	/** A plain byte, or null when it is the no-data mark (0xFF or 0xFE). */
	fun validU8(value: Byte): Int? = (value.toInt() and 0xFF).takeIf { it < 0xFE }

	fun date(bytes: ByteArray, at: Int): LocalDate? {
		if (bytes.size < at + 3) return null
		val year = byte(bytes[at]) ?: return null
		val month = byte(bytes[at + 1]) ?: return null
		val day = byte(bytes[at + 2]) ?: return null
		return runCatching { LocalDate(2000 + year, month, day) }.getOrNull()
	}

	/** Year, month, day, hour, minute (and second when [withSeconds]) as BCD bytes. */
	fun dateTime(bytes: ByteArray, at: Int, withSeconds: Boolean = false): LocalDateTime? {
		if (bytes.size < at + if (withSeconds) 6 else 5) return null
		val date = date(bytes, at) ?: return null
		val hour = byte(bytes[at + 3]) ?: return null
		val minute = byte(bytes[at + 4]) ?: return null
		val second = if (withSeconds) byte(bytes[at + 5]) ?: return null else 0
		return runCatching { LocalDateTime(date.year, date.month, date.day, hour, minute, second) }.getOrNull()
	}
}

/** Little-endian reads, kept small so the decoders need no platform byte buffers. */
internal fun ByteArray.u8(at: Int): Int = this[at].toInt() and 0xFF

internal fun ByteArray.u16le(at: Int): Int = u8(at) or (u8(at + 1) shl 8)

internal fun ByteArray.u32le(at: Int): Long =
	(u8(at).toLong()) or (u8(at + 1).toLong() shl 8) or (u8(at + 2).toLong() shl 16) or (u8(at + 3).toLong() shl 24)

internal fun ByteArray.i32le(at: Int): Int = u32le(at).toInt()

internal fun ByteArray.f32le(at: Int): Float = Float.fromBits(i32le(at))

internal fun ByteArray.startsWith(vararg prefix: Int): Boolean =
	size >= prefix.size && prefix.indices.all { this[it] == prefix[it].toByte() }

internal fun bytesOf(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }
