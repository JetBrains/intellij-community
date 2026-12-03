
package demo;

import genericapi.Api;
import genericapi.Imported;

class Map {
  <K, V> void put(K k, V v) {}

  <T> void create() {}

  <T, U> void pick(Object value, Object label) {}

  <T> void pick(String value, T label) {}
}

class U {
  void test(String value) {
    Map m = new Map();
    m.<String, Integer>put(null, 10);
    Api api = new Api();
    api.<String>keep(value);
    Imported item = api.item();
    api.<Imported>keep(item);
    m.<String>create();
    m.<String, Integer>pick("value", "label");
  }
}
