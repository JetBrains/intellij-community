// DEPENDENCY: Declarations.kt
// INJECTION_CONFIG: rules.txt
import library.InjectClass

fun usage() {
    InjectClass("<constructor/>").regularHost("<method/>")
}
