// DEPENDENCY: Declarations.kt
// INJECTION_CONFIG: rules.txt
import library.Parser

fun usage() {
    Parser().withContext(xml = "<named/>", plain = "<plain/>")
}
