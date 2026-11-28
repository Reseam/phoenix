// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.phoenix.extractor

import app.reseam.patch.invoke
import app.reseam.patch.patch

/** Where the dump lands in the output APK; `just schema` copies it into the runtime. */
internal const val SCHEMA_ASSET = "assets/reseam-patches/phoenix-schema.json"

val dumpPhoenixSchema = patch(ExtractorStrings.dumpPhoenixSchema) {
    description(ExtractorStrings.dumpPhoenixSchemaDescription)
    compatibleWith("com.discord"())

    execute {
        val versionCode = manifest.edit { findByTag("manifest").single()["android:versionCode"]!!.toInt() }
        val bridge = Bridge(bytecode)
        val schema = HostSchema(versionCode, HostModules(bridge).modules(), HostEvents(bridge).events(), ViewProps(bridge).props())
        check(bridge.failures.isEmpty()) { "the schema has values it cannot read exactly:\n" + bridge.failures.joinToString("\n") }
        files.write(SCHEMA_ASSET, schema.toJson().toByteArray())
    }
}
