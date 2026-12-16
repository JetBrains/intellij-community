// ALLOW_SOURCE_MODIFICATION
// INJECT_LANGUAGE: RegExp
import org.intellij.lang.annotations.Language

fun consume(value: String) {}

fun usage() {
    consume("<caret>one|two")
    consume("three|four")
}
