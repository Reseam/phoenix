// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

import app.reseam.discord.phoenix.discord.Guild
import app.reseam.discord.phoenix.discord.GuildMember

// The color of the member's highest role that has one, as an opaque view color.
fun Guild.roleColor(member: GuildMember): Long? = roles.filter { it.id in member.roles && it.color != 0L }
    .maxByOrNull { it.position }?.let { opaque(it.color.toInt()) }

// View colors are ARGB, unsigned on the wire.
fun opaque(rgb: Int): Long = 0xFF000000L or (rgb.toLong() and 0xFFFFFFL)
