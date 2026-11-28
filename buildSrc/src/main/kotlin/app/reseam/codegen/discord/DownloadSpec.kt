// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.codegen.discord

import java.net.URI
import java.security.MessageDigest
import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction

/** Downloads a pinned file and fails unless it has the expected SHA-256. */
@CacheableTask
abstract class DownloadSpec : DefaultTask() {
    @get:Input abstract val url: Property<String>

    @get:Input abstract val sha256: Property<String>

    @get:OutputFile abstract val output: RegularFileProperty

    @TaskAction
    fun download() {
        val file = output.get().asFile
        if (file.isFile && sha256(file.readBytes()) == sha256.get()) return
        val bytes = URI(url.get()).toURL().openStream().use { it.readBytes() }
        val actual = sha256(bytes)
        check(actual == sha256.get()) { "${url.get()} has SHA-256 $actual, expected ${sha256.get()}" }
        file.writeBytes(bytes)
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
