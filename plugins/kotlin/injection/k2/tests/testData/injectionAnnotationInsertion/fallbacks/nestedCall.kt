// INJECT_LANGUAGE: RegExp
import org.intellij.lang.annotations.Language

fun consume(values: List<String>) {}

fun usage() {
    consume(listOf("<caret>one|two"))
}
