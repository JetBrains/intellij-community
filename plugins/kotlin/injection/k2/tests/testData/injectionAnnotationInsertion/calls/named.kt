// INJECT_LANGUAGE: RegExp
import org.intellij.lang.annotations.Language

fun consume(plain: String, value: String) {}

fun usage() {
    consume(value = "<caret>one|two", plain = "plain")
}
