package pkg;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

public class TestAnnotationArrayClassValues {
  @Types({String[].class, int[].class, String.class, int[][].class})
  public void m() { }

  @Retention(RetentionPolicy.RUNTIME)
  @interface Types {
    Class<?>[] value();
  }
}
