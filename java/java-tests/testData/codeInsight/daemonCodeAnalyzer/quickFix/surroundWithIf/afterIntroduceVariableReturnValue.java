// "Introduce variable and surround with 'if (string != null)'" "true-preview"
import org.jetbrains.annotations.Nullable;

class A {
    native @Nullable String getString();

    int test() {
        String string = getString();
        if (string != null) {
            return string.length();
        }
        return 0;
    }
}
