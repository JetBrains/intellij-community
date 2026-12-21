// CHECK_KOTLIN_SYNTAX
import org.intellij.lang.annotations.Language;

class JavaHost {
    @Language("kotlin")
    String code = "@file:Suppress(\"UNUSED_VARIABLE\")\n\nimport foo.bar\n\nval q = 1";
}
