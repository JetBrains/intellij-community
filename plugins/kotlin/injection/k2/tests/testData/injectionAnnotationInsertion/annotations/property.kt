// INJECT_LANGUAGE: RegExp
import org.intellij.lang.annotations.Language

annotation class Ann(val value: String, val plain: String = "")

class Usage {
    @Ann("<caret>one|two", plain = "plain")
    val first = 1

    @Ann("three|four")
    val second = 2
}
