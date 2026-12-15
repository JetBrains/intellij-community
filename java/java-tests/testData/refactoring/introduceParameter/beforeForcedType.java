import java.util.*;

class Test {
    int foo() {
        return <selection>new ArrayList<String>()</selection>.size();
    }

    void bar() {
        foo();
    }
}
