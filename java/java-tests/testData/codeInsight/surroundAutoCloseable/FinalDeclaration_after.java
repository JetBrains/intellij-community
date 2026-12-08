import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;

class C {
    void m(File file) throws IOException {
        try (final /*1*/ FileInputStream/*2*/ fileInputStream/*3*/ =/*4*/ new FileInputStream(file)) {<caret>
        }
    }
}
