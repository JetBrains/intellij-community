// DEPENDENCY: Declarations.kt
// INJECTION_CONFIG: rules.txt
import library.OtherParser
import library.Parser

fun usage() {
    Parser().parse("<method/>")
    Parser().parse("<overload/>", "<plain/>")
    OtherParser().parse("<other/>")
}
