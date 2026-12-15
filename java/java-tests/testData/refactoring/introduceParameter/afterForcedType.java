import java.util.*;

class Test {
    int foo(List<String> anObject) {
        return anObject.size();
    }

    void bar() {
        foo(new ArrayList<String>());
    }
}
