// INJECT_LANGUAGE: RegExp
import org.intellij.lang.annotations.Language

fun consume(value: String) {
    consume("""
        <caret>one|two
    """.trimIndent())
}
