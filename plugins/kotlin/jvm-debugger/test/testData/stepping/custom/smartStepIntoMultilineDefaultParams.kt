package smartStepIntoMultilineDefaultParams

fun foo(
    a: Int = 1,
    b: Int = 2,
): Int {
    return a + b
}

fun runIt(
    a: Int = 1,
    block: () -> Unit,
) {
    block()
}

fun bar() = 1

fun baz(
    a: Int,
    b: Int = bar(),
    block: () -> Unit,
) {
    block()
}

fun main() {
    // SMART_STEP_INTO_BY_INDEX: 2
    // RESUME: 1
    //Breakpoint!
    val x = bar() + foo()

    // SMART_STEP_INTO_BY_INDEX: 2
    // RESUME: 1
    //Breakpoint!
    runIt {
        println()
    }

    // SMART_STEP_INTO_BY_INDEX: 2
    // RESUME: 1
    //Breakpoint!
    baz(1) {
        println()
    }
}
