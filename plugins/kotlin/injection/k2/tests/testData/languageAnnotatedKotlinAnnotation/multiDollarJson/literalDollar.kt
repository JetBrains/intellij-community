import org.intellij.lang.annotations.Language

@Language("JSON")
val json = $$"""
  {
    "$schema": "schema.json",
    "$ref": "#/definitions/value"
  }""".trimIndent()
