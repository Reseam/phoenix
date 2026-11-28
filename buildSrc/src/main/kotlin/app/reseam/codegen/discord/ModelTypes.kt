// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.codegen.discord

import com.squareup.kotlinpoet.BOOLEAN
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.LONG
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.STRING
import com.squareup.kotlinpoet.TypeSpec
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/** Discord's objects as open views, and its enums as value classes. */
class ModelTypes(private val model: ApiModel, private val properties: PropertyCode) {
    fun objectView(definition: Definition.Object): TypeSpec = view(model.modelClass(definition.name))
        .addModifiers(KModifier.OPEN)
        .addProperties(definition.properties.map(properties::property))
        .build()

    fun constants(definition: Definition.Constants): TypeSpec {
        val type = model.modelClass(definition.name)
        val valueType = if (definition.scalar == Scalar.STRING) STRING else LONG
        val companion = TypeSpec.companionObjectBuilder()
        definition.values.distinctBy { constantName(it.first) }.forEach { (title, value) ->
            companion.addProperty(PropertySpec.builder(constantName(title), type).initializer("%T(%L)", type, literal(value)).build())
        }
        return TypeSpec.classBuilder(type)
            .addModifiers(KModifier.VALUE)
            .addAnnotation(JvmInline::class)
            .primaryConstructor(FunSpec.constructorBuilder().addParameter("value", valueType).build())
            .addProperty(PropertySpec.builder("value", valueType).initializer("value").build())
            .addType(companion.build())
            .apply { if (definition.flags) addFunctions(flagOperators(type)) }
            .build()
    }

    private fun flagOperators(type: ClassName) = listOf(
        FunSpec.builder("or").addModifiers(KModifier.INFIX).addParameter("other", type).returns(type)
            .addStatement("return %T(value or other.value)", type).build(),
        FunSpec.builder("minus").addModifiers(KModifier.OPERATOR).addParameter("other", type).returns(type)
            .addStatement("return %T(value and other.value.inv())", type).build(),
        FunSpec.builder("contains").addModifiers(KModifier.OPERATOR).addParameter("other", type).returns(BOOLEAN)
            .addStatement("return value and other.value == other.value").build(),
    )

    private fun literal(value: JsonPrimitive): CodeBlock = when {
        value.isString -> CodeBlock.of("%S", value.content)
        value.longOrNull != null -> CodeBlock.of("%LL", value.longOrNull)
        else -> CodeBlock.of("%L", value.booleanOrNull ?: value.content)
    }

    private fun constantName(title: String) = title.uppercase().replace(Regex("[^A-Z0-9]+"), "_").trim('_')
        .let { if (it.first().isDigit()) "_$it" else it }
}

/** A class holding [JSON_OBJECT] as its `json`, the base of every view; with no JSON it starts empty. */
internal fun view(type: ClassName): TypeSpec.Builder = TypeSpec.classBuilder(type)
    .primaryConstructor(FunSpec.constructorBuilder().addParameter("json", JSON_OBJECT).build())
    .addFunction(FunSpec.constructorBuilder().callThisConstructor(CodeBlock.of("%T()", JSON_OBJECT)).build())
    .addProperty(PropertySpec.builder("json", JSON_OBJECT, KModifier.OVERRIDE).initializer("json").build())
    .addSuperinterface(DISCORD_OBJECT)
