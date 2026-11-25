// SHOW_KOTLIN_VARIABLES
// ATTACH_LIBRARY: valueClassNameClash

package frameInlineClassNameClash

class Outer {
    @JvmInline
    value class Inner(val a: Int)
}

fun test(inner: Outer.Inner) {
    //Breakpoint!
    println()
}

fun main() {
    // The library class has the same fq name as the inline class, but it has no box-impl
    Class.forName("frameInlineClassNameClash.Outer.Inner")
    test(Outer.Inner(1))
}

// PRINT_FRAME
