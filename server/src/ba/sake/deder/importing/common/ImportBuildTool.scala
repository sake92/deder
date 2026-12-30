package ba.sake.deder.importing.common

enum ImportBuildTool(val cliName: String):
  case sbt extends ImportBuildTool("sbt")
  case maven extends ImportBuildTool("maven")
  case scalacli extends ImportBuildTool("scala-cli")
