package org.choirmulticam

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Dependency-free subset of JSON Schema adequate for the schemas in protocol/:
 * type, required, properties, additionalProperties=false, const, enum, pattern,
 * minLength, minimum, items. Keeps the contract test JVM-only (no Android runtime,
 * no Jackson) so it runs the same in CI and locally.
 */
object SchemaCheck {

    fun validate(schemaFile: File, instanceFile: File): List<String> {
        val schema = JSONObject(schemaFile.readText())
        val instance = JSONObject(instanceFile.readText())
        val errors = mutableListOf<String>()
        validateObject(schema, instance, "$", errors)
        return errors
    }

    private fun validateObject(
        schema: JSONObject,
        instance: JSONObject,
        path: String,
        errors: MutableList<String>,
    ) {
        val required = schema.optJSONArray("required") ?: JSONArray()
        for (i in 0 until required.length()) {
            val key = required.getString(i)
            if (!instance.has(key)) errors += "$path.$key: required but missing"
        }
        val properties = schema.optJSONObject("properties") ?: JSONObject()
        val additionalAllowed = schema.optBoolean("additionalProperties", true)
        val keys = instance.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val propertySchema = properties.optJSONObject(key)
            if (propertySchema == null) {
                if (!additionalAllowed) errors += "$path.$key: not allowed by schema"
                continue
            }
            validateValue(propertySchema, instance.get(key), "$path.$key", errors)
        }
    }

    private fun validateValue(
        schema: JSONObject,
        value: Any?,
        path: String,
        errors: MutableList<String>,
    ) {
        if (value is JSONObject) {
            validateObject(schema, value, path, errors)
            return
        }
        if (value is JSONArray) {
            val itemSchema = schema.optJSONObject("items")
            if (itemSchema != null) {
                for (i in 0 until value.length()) {
                    validateValue(itemSchema, value.get(i), "$path[$i]", errors)
                }
            }
            return
        }

        val type = schema.optString("type", "")
        val typeOk = when (type) {
            "string" -> value is String
            "integer" -> value is Int || value is Long
            "number" -> value is Number
            "boolean" -> value is Boolean
            "" -> true
            else -> true
        }
        if (!typeOk) {
            errors += "$path: expected $type, was ${value?.let { it::class.simpleName }}"
            return
        }

        if (schema.has("const") && schema.get("const") != value) {
            errors += "$path: expected const ${schema.get("const")}, was $value"
        }
        val enum = schema.optJSONArray("enum")
        if (enum != null) {
            var match = false
            for (i in 0 until enum.length()) if (enum.get(i) == value) match = true
            if (!match) errors += "$path: $value is not one of $enum"
        }
        if (value is String) {
            if (schema.has("pattern") && !Regex(schema.getString("pattern")).matches(value)) {
                errors += "$path: '$value' does not match ${schema.getString("pattern")}"
            }
            if (schema.has("minLength") && value.length < schema.getInt("minLength")) {
                errors += "$path: shorter than minLength ${schema.getInt("minLength")}"
            }
        }
        if (value is Number && schema.has("minimum") && value.toDouble() < schema.getDouble("minimum")) {
            errors += "$path: $value is below minimum ${schema.getDouble("minimum")}"
        }
    }
}
