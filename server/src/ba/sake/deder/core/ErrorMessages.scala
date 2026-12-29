package ba.sake.deder.core

import java.nio.file.FileSystemException

object ErrorMessages {

  /** Message for an error shown to users (CLI, BSP, summaries).
    *
    * `FileSystemException`s (`NoSuchFileException`, `AccessDeniedException`, ...) carry only the path as their message,
    * so a bare `e.getMessage` reads as just a path. Those, and exceptions without a message, get their class name.
    */
  def describe(e: Throwable): String =
    Option(e.getMessage).filter(_.trim.nonEmpty) match {
      case None                                             => e.getClass.getSimpleName
      case Some(msg) if e.isInstanceOf[FileSystemException] => s"${e.getClass.getSimpleName}: $msg"
      case Some(msg)                                        => msg
    }
}
