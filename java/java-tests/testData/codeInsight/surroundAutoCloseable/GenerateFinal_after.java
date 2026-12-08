import java.io.*;

class C {
    void m(File file) throws IOException {
        try (final FileInputStream fileInputStream<caret> = new FileInputStream(file)) {
        }//comment after expr
    }
}