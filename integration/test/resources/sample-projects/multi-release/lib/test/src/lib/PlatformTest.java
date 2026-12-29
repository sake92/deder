package lib;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class PlatformTest {
    @Test
    public void usesTheClassesForTheJavaVersion() {
        String forced = System.getProperty("jdk.util.jar.version");
        assertEquals(forced == null ? "21/17 helper" : "base/base helper", Platform.describe());
    }
}
