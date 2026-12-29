package ba.sake.deder.core

import java.nio.file.NoSuchFileException
import java.nio.file.attribute.FileTime

/** What a config file looked like when it was loaded, to notice a change without reading it. */
case class ConfigFileStamp(modifiedAt: FileTime, size: Long)

object ConfigFileStamp {

  /** The stamps of the files that exist, so a created or deleted file is a difference too. */
  def of(files: Set[os.Path]): Map[os.Path, ConfigFileStamp] =
    files.flatMap { file =>
      try {
        val info = os.stat(file)
        Some(file -> ConfigFileStamp(info.mtime, info.size))
      } catch case _: NoSuchFileException => None
    }.toMap
}
