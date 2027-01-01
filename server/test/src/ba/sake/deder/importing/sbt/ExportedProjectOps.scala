package ba.sake.deder.importing.sbt

extension (pe: ExportedProjectExportFile)
  def withMain(change: ConfigurationExport => ConfigurationExport): ExportedProjectExportFile =
    pe.copy(payload = pe.payload.withConfiguration("compile")(change))
  def withTest(change: ConfigurationExport => ConfigurationExport): ExportedProjectExportFile =
    pe.copy(payload = pe.payload.withConfiguration("test")(change))

extension (project: ProjectExport)
  def withConfiguration(name: String)(change: ConfigurationExport => ConfigurationExport): ProjectExport =
    project.copy(configurations = project.configurations.map(c => if c.name == name then change(c) else c))
