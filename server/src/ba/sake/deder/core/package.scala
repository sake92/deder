package ba.sake.deder.core

import scala.collection.mutable
import scala.jdk.CollectionConverters.*
import ba.sake.tupson.JsonRW

given JsonRW[os.Path] =
  JsonRW[String].emap(str => scala.util.Try(os.Path(str)).toEither.left.map(e => s"Invalid path: ${e.getMessage}"))(
    _.toString
  )
