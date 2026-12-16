// INJECT_LANGUAGE: RegExp
import org.intellij.lang.annotations.Language

class Parser {
    fun parse(value: String) {}
}

fun usage(parser: Parser?) {
    parser?.parse("<caret>one|two")
}
