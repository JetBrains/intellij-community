// INJECT_LANGUAGE: RegExp
import org.intellij.lang.annotations.Language

fun consume(value: String) {}

fun usage(text: String) {
    consume(text.trimMargin("<caret>|"))
}
