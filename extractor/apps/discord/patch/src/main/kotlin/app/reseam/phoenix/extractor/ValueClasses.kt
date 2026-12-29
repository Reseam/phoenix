// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.phoenix.extractor

internal const val STRING = "Ljava/lang/String;"
internal const val OBJECT = "Ljava/lang/Object;"
internal val NUMBER_BOXES = setOf("Ljava/lang/Number;", "Ljava/lang/Integer;", "Ljava/lang/Long;", "Ljava/lang/Double;", "Ljava/lang/Float;")

/** The classes Java holds a view prop's number, record and list in. */
internal class ValueClasses(val number: String, val record: String, val list: String) {
    fun own(type: String) = type in setOf(number, record, list) || type in NUMBER_BOXES

    /** The type of a value code checks for or casts to [type]. */
    fun typeOf(type: String): WireType? = when (type) {
        "Ljava/lang/Boolean;" -> WireType.Scalar.BOOLEAN
        STRING -> WireType.Scalar.STRING
        "Ljava/lang/Integer;" -> WireType.Scalar.INT
        "Ljava/lang/Long;" -> WireType.Scalar.LONG
        "Ljava/lang/Double;", "Ljava/lang/Float;", "Ljava/lang/Number;" -> WireType.Scalar.DOUBLE
        record -> WireType.Record(emptyList())
        list -> WireType.ListOf(WireType.Dynamic)
        else -> null
    }
}
