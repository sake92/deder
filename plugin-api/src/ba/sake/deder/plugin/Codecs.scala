package ba.sake.deder.plugin

import ba.sake.tupson.JsonRW

// Keep this file name: top-level definitions compile into the class `Codecs$package`.

/** JSON for absolute paths, for task results holding paths. Import it with `import ba.sake.deder.plugin.given`. */
given osPathJsonRW: JsonRW[os.Path] = JsonRW[String].bimap(os.Path(_))(_.toString)
