// SHOW_KOTLIN_VARIABLES

package frameInlineClassNotLoaded

// A literal of an unsigned type does not load its class, so the debugger loads the class to show the value
fun test(us: UShort) {
    //Breakpoint!
    println()
}

fun main() {
    test(5u)
}

// PRINT_FRAME
