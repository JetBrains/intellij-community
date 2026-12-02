// FILE: keywordNamedFieldInJavaFrame.kt
import forTests.JavaInspector

class Holder(val default: Int, val `when`: Int)

fun main() {
    JavaInspector.inspect(Holder(1, 2))
}

// ADDITIONAL_BREAKPOINT: JavaInspector.java / inspect here

// A Java frame gets a Java expression. Java has no expression for the field `default`.
// VARIABLE_PATH: h.default
// EVAL_EXPRESSION: <none>
// VARIABLE_PATH: h.when
// EVAL_EXPRESSION: ((Holder)h).when

// FILE: forTests/JavaInspector.java
package forTests;

public class JavaInspector {
    public static void inspect(Object h) {
        // inspect here
        System.out.println(h);
    }
}
