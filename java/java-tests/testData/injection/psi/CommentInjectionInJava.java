public class Smth {
  // language=XML
  int noIntInj = 12345;

  // language=XML
  String s = "<a>" + "</a>";

  // language=XML
  private String s = "<a>" + "</a>";

  // language=XML
  @NotNull
  private String s = " <a> " + " </a>";

  // language=XML
  @SomeAnno("<a>" + "</a>")
  String foo(String str) {
    foo(/*language=XML*/ "<a/>");
    final String table = "test";

    // language=XML
    String s = " <a>  " + " <b/> " + table;
    str += "no-injection";
    if (false) {
      // language=XML
      return ("<a>" + "</a>");
    }
    // language=XML
    return "<a>" + "</a>";
  }
}