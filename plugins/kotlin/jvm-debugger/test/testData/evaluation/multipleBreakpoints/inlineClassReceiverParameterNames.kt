// SHOW_KOTLIN_VARIABLES

package inlineClassReceiverParameterNames

inline class A(val i: Int) {
    fun foo(v: Int): Int {
        // EXPRESSION: "$this|$i|$v|${i + v}"
        // RESULT: "A(i=1)|1|2|3": Ljava/lang/String;
        //Breakpoint!
        return i + v
    }
}

fun A.bar(): Int {
    // EXPRESSION: "$this|$i|${this.i}"
    // RESULT: "A(i=1)|1|1": Ljava/lang/String;
    //Breakpoint!
    return this.i
}

fun main() {
    val a = A(1)
    a.foo(2)
    a.bar()
}

// PRINT_FRAME
