// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

internal object Gates {
    private val ALWAYS = { true }
    private val current = ThreadLocal<() -> Boolean>()

    fun current(): () -> Boolean = current.get() ?: ALWAYS

    fun <T> within(enabled: (() -> Boolean)?, block: () -> T): T {
        val outer = current.get()
        current.set(enabled)
        try {
            return block()
        } finally {
            current.set(outer)
        }
    }
}
