// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.codegen.discord

import kotlinx.serialization.json.JsonPrimitive

enum class Scalar { STRING, LONG, DOUBLE, BOOLEAN, ANY }

/** The type of a value, before nullability. */
sealed interface Shape {
    data class Of(val scalar: Scalar) : Shape

    data class Ref(val schema: String) : Shape

    data class ListOf(val item: Shape) : Shape

    data class MapOf(val value: Shape) : Shape

    /** One of several objects, which the docs give no field to tell apart. */
    data class Union(val variants: List<String>) : Shape
}

data class Typed(val shape: Shape, val nullable: Boolean)

/** A field: [optional] when it may be missing, its type nullable when it may be null. */
data class Property(val wireName: String, val type: Typed, val optional: Boolean) {
    val nullable get() = optional || type.nullable
}

/** A documented structure or enum, by its Kotlin name. */
sealed interface Definition {
    val name: String

    data class Object(override val name: String, val properties: List<Property>) : Definition

    /** An enum; [flags] when its values are bits, which combine. */
    data class Constants(override val name: String, val scalar: Scalar, val values: List<Pair<String, JsonPrimitive>>, val flags: Boolean) : Definition
}
