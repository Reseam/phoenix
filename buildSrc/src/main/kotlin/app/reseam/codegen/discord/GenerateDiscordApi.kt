// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.codegen.discord

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Generates the typed Phoenix API: Discord's objects and gateway events from userdoccers' pages,
 * and the host bridge's calls and events from the extracted schema. [untyped] lists what the docs
 * leave untyped, so a docs bump shows what it gained or lost.
 */
@CacheableTask
abstract class GenerateDiscordApi : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val pages: DirectoryProperty

    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val hostSchema: RegularFileProperty

    @get:OutputDirectory abstract val output: DirectoryProperty

    /** Holds `META-INF/phoenix/host-names.txt`, which a patch checks against the app's own name table. */
    @get:OutputDirectory abstract val resources: DirectoryProperty

    @get:OutputFile abstract val untyped: RegularFileProperty

    @TaskAction
    fun generate() {
        val directory = output.get().asFile.apply { deleteRecursively() }
        val root = pages.get().asFile
        val docs = Userdoccers(root.walk().filter { it.extension == "mdx" }.map { Page(it.relativeTo(root).path.removeSuffix(".mdx"), it.readText()) }.toList())
        DiscordApi(docs.definitions, docs.events, docs.routes).write(directory)
        val schema = hostSchema.get().asFile.readText()
        val host = HostApi(schema)
        host.write(directory)
        ViewApi(schema).write(directory)
        resources.get().asFile.apply { deleteRecursively() }.resolve("META-INF/phoenix/host-names.txt")
            .apply { parentFile.mkdirs() }.writeText(host.names().joinToString("\n", postfix = "\n"))
        untyped.get().asFile.writeText(docs.untyped.joinToString("\n", postfix = "\n"))
    }
}
