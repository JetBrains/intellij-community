import java.io.File;

import static <error descr="Cannot resolve symbol 'foo'">foo</error>.Util.File;

class Test {
  File test(Object o) {
    o.equals(<error descr="Expression expected">File</error>);
    return null;
  }
}