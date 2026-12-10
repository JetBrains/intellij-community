// FILE: genericCastOnMapEntryInJavaFrame.kt
import forTests.JavaMapInspector

fun main() {
    JavaMapInspector.inspect()
}

// ADDITIONAL_BREAKPOINT: JavaMapInspector.java / inspect here

// KTIJ-41044: in a Java frame, the key and the value of a Map entry get the runtime cast too.
// VARIABLE_PATH: values.0.value.v
// EVAL_EXPRESSION: ((B)((HashMap.Node)values.entrySet().toArray()[0]).getValue()).v
// EVAL_RESULT: value
// VARIABLE_PATH: typed.0.value.v
// EVAL_EXPRESSION: ((B)((HashMap.Node)typed.entrySet().toArray()[0]).getValue()).v
// EVAL_RESULT: typed

// FILE: forTests/JavaMapInspector.java
package forTests;

import java.util.HashMap;
import java.util.Map;

public class JavaMapInspector {
    public interface I {}

    public static class B implements I {
        public final String v;
        public B(String v) { this.v = v; }
    }

    public static void inspect() {
        Map<String, I> values = new HashMap<>();
        values.put("k", new B("value"));
        Map<String, B> typed = new HashMap<>();
        typed.put("t", new B("typed"));
        // inspect here
        System.out.println(values.size() + typed.size());
    }
}
