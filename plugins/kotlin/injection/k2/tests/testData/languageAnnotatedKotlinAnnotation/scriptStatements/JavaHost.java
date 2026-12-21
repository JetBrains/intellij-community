// CHECK_KOTLIN_SYNTAX
import org.intellij.lang.annotations.Language;

class JavaHost {
    @Language("kotlin")
    String code = "println(\"Hello from Kotlin!\")\nfor (arg in args) {\n    println(\"arg: \" + arg)\n}";
}
