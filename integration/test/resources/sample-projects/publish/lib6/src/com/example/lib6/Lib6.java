package com.example.lib6;

import org.apache.commons.lang3.tuple.Pair;

/** Uses a compile-only type in its public API. */
public class Lib6 {
  public static Pair<String, String> pair() {
    return Pair.of("a", "b");
  }
}
