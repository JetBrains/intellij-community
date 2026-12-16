import org.intellij.lang.annotations.Language;

public @interface JavaFragmentAnn {
    @Language(value = "XML", prefix = "<tag>", suffix = "</tag>") String value();
}
