// INJECT_LANGUAGE: RegExp
import org.intellij.lang.annotations.Language

fun String.trimIndent(): String = this
fun consume(value: String) {}

fun usage() {
    consume("<caret>one|two".trimIndent())
}
