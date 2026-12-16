// INJECT_LANGUAGE: RegExp
import org.intellij.lang.annotations.Language

class Pattern(val value: String)

fun usage() {
    Pattern("<caret>one|two")
}
