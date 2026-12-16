// INJECT_LANGUAGE: RegExp
import org.intellij.lang.annotations.Language

fun <T> consume(value: String, context: T) {}

fun usage() {
    consume("<caret>one|two", 123)
}
