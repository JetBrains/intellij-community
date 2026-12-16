// EXPECTED_ERROR: [UNRESOLVED_REFERENCE]
// INJECT_LANGUAGE: RegExp
import org.intellij.lang.annotations.Language

fun usage() {
    missing("<caret>one|two")
}
