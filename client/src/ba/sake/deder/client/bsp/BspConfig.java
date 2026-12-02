package ba.sake.deder.client.bsp;

import java.util.List;
import io.avaje.jsonb.Json;

/** Content of .bsp/deder-bsp.json (BSP connection file). */
@Json
public record BspConfig(String name, List<String> argv, String version, String bspVersion, List<String> languages) {
}
