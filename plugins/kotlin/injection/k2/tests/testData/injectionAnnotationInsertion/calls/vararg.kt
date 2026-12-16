// INJECT_LANGUAGE: RegExp
import org.intellij.lang.annotations.Language

fun consume(vararg value: String) {}

fun usage() {
    consume("one|two", "<caret>three|four")
}
