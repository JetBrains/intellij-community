// INJECT_LANGUAGE: RegExp
import org.intellij.lang.annotations.Language

annotation class Ann(val value: String)

@Ann("<caret>one|two")
fun usage() {}
