// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

import app.reseam.codegen.discord.DownloadSpec
import app.reseam.codegen.discord.GenerateDiscordApi
import org.gradle.api.credentials.HttpHeaderCredentials
import org.gradle.authentication.http.HttpHeaderAuthentication

plugins {
    kotlin("jvm") version embeddedKotlinVersion
    `maven-publish`
}

group = "app.reseam"
version = providers.gradleProperty("phoenixVersion").orElse("0.0.0-local").get().removePrefix("v")

kotlin { jvmToolchain(17) }

val androidHome: String = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT") ?: error("ANDROID_HOME is not set; the runtime compiles against android.jar")
val androidJar = file("$androidHome/platforms/android-36/android.jar")

dependencies {
    // Android's own classes: org.json and Log, which the app already has.
    compileOnly(files(androidJar))
    testImplementation(kotlin("test"))
    testImplementation("org.json:json:20240303")
}

tasks.test { useJUnitPlatform() }

tasks.jar { from(rootProject.file("NOTICE")) { into("META-INF") } }

val userdoccersCommit = "bbd05352523ca466e8a1b36cea7897aa5e6c941e"

val userdoccersArchive = tasks.register<DownloadSpec>("userdoccersArchive") {
    url = "https://codeload.github.com/discord-userdoccers/discord-userdoccers/tar.gz/$userdoccersCommit"
    sha256 = "1e7273195663d78efdd7330a0b85a77da5d26e05e0bf4d6ed34ec7492d5bfba1"
    output = layout.buildDirectory.file("userdoccers/userdoccers.tar.gz")
}

val userdoccersPages = tasks.register<Sync>("userdoccersPages") {
    from(userdoccersArchive.map { tarTree(resources.gzip(it.output)) }) {
        include("*/pages/**/*.mdx")
        eachFile { path = path.substringAfter("/pages/") }
        includeEmptyDirs = false
    }
    into(layout.buildDirectory.dir("userdoccers/pages"))
}

val discordApi = tasks.register<GenerateDiscordApi>("discordApi") {
    pages = layout.dir(userdoccersPages.map { it.destinationDir })
    hostSchema = layout.projectDirectory.file("host-schema.json")
    output = layout.buildDirectory.dir("generated/discord-api")
    resources = layout.buildDirectory.dir("generated/discord-resources")
    untyped = layout.buildDirectory.file("generated/untyped.txt")
}

sourceSets.main {
    kotlin.srcDir(discordApi.flatMap { it.output })
    resources.srcDir(discordApi.flatMap { it.resources })
}

publishing {
    publications.create<MavenPublication>("runtime") {
        artifactId = "phoenix-runtime"
        from(components["java"])
    }
    repositories {
        maven {
            name = "Forgejo"
            url = uri("https://git.reseam.app/api/packages/reseam/maven")
            credentials(HttpHeaderCredentials::class) {
                name = "Authorization"
                value = providers.environmentVariable("FORGEJO_PACKAGES_TOKEN").map { "token $it" }.orElse("").get()
            }
            authentication { create<HttpHeaderAuthentication>("header") }
        }
    }
}
