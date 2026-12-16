// INJECT_LANGUAGE: RegExp
import org.intellij.lang.annotations.Language

annotation class Ann(val value: String)

class Usage(@Ann("<caret>one|two") val number: Int)
