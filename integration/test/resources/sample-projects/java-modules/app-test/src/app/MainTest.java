package app;

import org.junit.Assert;
import org.junit.Test;

public class MainTest {
  @Test
  public void greeting() {
    Assert.assertEquals("Hello lib", Main.greeting());
  }
}
