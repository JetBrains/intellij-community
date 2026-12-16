// INJECT_LANGUAGE: RegExp
import org.intellij.lang.annotations.Language

annotation class Ann(vararg val value: String)

@Ann(value = ["<caret>one|two", "three|four"])
class Usage
