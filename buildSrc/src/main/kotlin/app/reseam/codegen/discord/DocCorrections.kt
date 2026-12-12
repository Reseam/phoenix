// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.codegen.discord

// Link targets the docs describe only in prose, with the type that prose states.
internal val PROSE_TYPES = mapOf(
    "reference#cdn-data" to Shape.Of(Scalar.STRING),
    "topics/errors#example-json-error-response" to Shape.Of(Scalar.ANY),
    "topics/errors#json" to Shape.Of(Scalar.ANY),
)

// Typos in the pinned docs' Type cells, by their exact text.
internal val ERRATA = mapOf(
    "IS08601 timestamp" to "ISO8601 timestamp",
    "map[str, str]" to "map[string, string]",
    "map[string, [search tab results](#search-tab-results-structure) object" to "map[string, [search tab results](#search-tab-results-structure) object]",
    "[profile badge](#profile-badge-structure) objcet" to "[profile badge](#profile-badge-structure) object",
    "private [guild member](/resources/guild#guild-member-object) object" to "[guild member](/resources/guild#guild-member-object) object",
    "promotion object" to "[promotion](/resources/promotion#promotion-object) object",
    "collectible object" to "[collectible product](/resources/collectibles#collectible-product-object) object",
    // The docs define no library application structure.
    "library application object" to "object",
    "array of snowflakes" to "array[snowflake]",
    "a partial [emoji](/resources/emoji#emoji-object) object" to "partial [emoji](/resources/emoji#emoji-object) object",
    "array[subblock](#subblock-structure) object]" to "array[[subblock](#subblock-structure) object]",
)

// Response fields the pinned docs name differently from what Discord sends, by route and documented name.
internal val RESPONSE_FIELD_ERRATA = mapOf(
    // Discord's own client reads the redirect from `location`.
    "POST /oauth2/authorize" to mapOf("url" to "location"),
)

// Definitions the docs give the same name on one page, by section, with the name each takes.
internal val RENAMES = mapOf(
    "resources/safety-hub#appeal-status" to "AppealStatusType",
    "resources/components#content-inventory-entry" to "ContentInventoryEntryComponent",
)

// Definitions no event or route reaches that the runtime's own code names.
internal val RUNTIME_DEFINITIONS = listOf("topics/permissions#bitwise-permission-flags")
