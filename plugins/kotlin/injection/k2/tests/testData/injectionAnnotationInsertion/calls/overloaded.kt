// INJECT_LANGUAGE: RegExp
import org.intellij.lang.annotations.Language

fun consume(value: String) {}
fun consume(number: Int, plain: String) {}

fun usage() {
    consume("<caret>one|two")
    consume(1, "plain")
}
