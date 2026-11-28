// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

private const val DISCORD_EPOCH = 1420070400000L

// When the id was made, in epoch milliseconds.
fun snowflakeTime(id: String) = (id.toLong() shr 22) + DISCORD_EPOCH

// An id made at [time], in epoch milliseconds, as Discord makes them.
fun snowflake(time: Long) = ((time - DISCORD_EPOCH) shl 22).toString()
