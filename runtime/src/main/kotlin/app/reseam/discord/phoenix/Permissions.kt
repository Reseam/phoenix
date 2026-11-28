// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

import app.reseam.discord.phoenix.discord.BitwisePermissionFlags
import app.reseam.discord.phoenix.discord.Channel
import app.reseam.discord.phoenix.discord.Guild
import app.reseam.discord.phoenix.discord.GuildMember
import app.reseam.discord.phoenix.discord.PermissionOverwrite
import app.reseam.discord.phoenix.discord.PermissionOverwriteType

private const val ALL = -1L

object Permissions {
    // The member's roles, @everyone included; the owner and administrators hold every permission.
    fun of(guild: Guild, member: GuildMember) = BitwisePermissionFlags(guildBits(guild, member))

    // Discord's resolution: the guild's permissions, then the channel's @everyone, role and member overwrites.
    fun of(guild: Guild, member: GuildMember, channel: Channel): BitwisePermissionFlags {
        val base = guildBits(guild, member)
        if (base == ALL) return BitwisePermissionFlags(ALL)
        val overwrites = channel.permissionOverwrites.orEmpty()
        val everyone = overwrites.firstOrNull { it.id == guild.id }.applyTo(base)
        val roles = overwrites.filter { it.type == PermissionOverwriteType.ROLE && it.id in member.roles }
        val withRoles = everyone and roles.bits { deny }.inv() or roles.bits { allow }
        return BitwisePermissionFlags(overwrites.firstOrNull { it.type == PermissionOverwriteType.MEMBER && it.id == member.user.id }.applyTo(withRoles))
    }

    private fun guildBits(guild: Guild, member: GuildMember): Long {
        if (member.user.id == guild.ownerId) return ALL
        val roles = guild.roles.associateBy { it.id }
        val base = (member.roles + guild.id).mapNotNull(roles::get).fold(0L) { bits, role -> bits or role.permissions.toLong() }
        return if (base and BitwisePermissionFlags.ADMINISTRATOR.value != 0L) ALL else base
    }

    private fun List<PermissionOverwrite>.bits(of: PermissionOverwrite.() -> String) = fold(0L) { bits, it -> bits or it.of().toLong() }

    private fun PermissionOverwrite?.applyTo(bits: Long) = if (this == null) bits else bits and deny.toLong().inv() or allow.toLong()
}
