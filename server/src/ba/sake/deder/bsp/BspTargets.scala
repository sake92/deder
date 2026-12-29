package ba.sake.deder.bsp

import scala.jdk.CollectionConverters.*
import ch.epfl.scala.bsp4j.*
import dependency.ScalaParameters
import ba.sake.deder.project.DederProjectStateData
import ba.sake.deder.core.{DederGlobals, DederPath}
import ba.sake.deder.config.DederProject
import ba.sake.deder.config.DederProject.{DederModule, ModuleType}

/** Describes Deder modules as BSP build targets. */
private[bsp] object BspTargets {

  def buildTarget(
      module: DederModule,
      projectStateData: DederProjectStateData,
      visibleModuleIds: Set[String]
  ): BuildTarget = {
    val id = buildTargetId(module)
    val isTestModule0 = isTestModule(module)

    val isAppModule = module.`type` match {
      case ModuleType.JAVA | ModuleType.SCALA => true
      case _                                  => false
    }
    val tags = List(
      List(BuildTargetTag.APPLICATION).filter(_ => isAppModule),
      List(BuildTargetTag.TEST).filter(_ => isTestModule0),
      List(BuildTargetTag.LIBRARY).filter(_ => !isTestModule0 && !isAppModule)
    ).flatten
    val languageIds = module.`type` match {
      case ModuleType.SCALA | ModuleType.SCALA_TEST | ModuleType.SCALA_JS | ModuleType.SCALA_JS_TEST |
          ModuleType.SCALA_NATIVE | ModuleType.SCALA_NATIVE_TEST =>
        List("scala", "java")
      case ModuleType.JAVA | ModuleType.JAVA_TEST => List("java")
    }
    val dependencies = module.moduleDeps.asScala.filter(dep => visibleModuleIds.contains(dep.id)).map(buildTargetId)
    val capabilities = new BuildTargetCapabilities()
    capabilities.setCanCompile(true)
    capabilities.setCanRun(isAppModule)
    capabilities.setCanTest(isTestModule0)
    capabilities.setCanDebug(false) // Metals does it for us https://github.com/scalameta/metals/issues/5928
    val buildTarget = new BuildTarget(id, tags.asJava, languageIds.asJava, dependencies.asJava, capabilities)
    buildTarget.setDisplayName(module.id)
    buildTarget.setBaseDirectory(DederPath(module.root).absPath.toNIO.toUri.toString)
    module match {
      case m: DederProject.ScalaJsModule =>
        val binaryVersion = ScalaParameters(m.scalaVersion).scalaBinaryVersion
        val scalaBuildTarget =
          new ScalaBuildTarget("org.scala-lang", m.scalaVersion, binaryVersion, ScalaPlatform.JS, List.empty.asJava)
        buildTarget.setData(scalaBuildTarget)
        buildTarget.setDataKind(BuildTargetDataKind.SCALA)
      case m: DederProject.ScalaNativeModule =>
        val binaryVersion = ScalaParameters(m.scalaVersion).scalaBinaryVersion
        val scalaBuildTarget =
          new ScalaBuildTarget("org.scala-lang", m.scalaVersion, binaryVersion, ScalaPlatform.NATIVE, List.empty.asJava)
        buildTarget.setData(scalaBuildTarget)
        buildTarget.setDataKind(BuildTargetDataKind.SCALA)
      case m: DederProject.ScalaModule =>
        val binaryVersion = ScalaParameters(m.scalaVersion).scalaBinaryVersion
        val scalaBuildTarget =
          new ScalaBuildTarget("org.scala-lang", m.scalaVersion, binaryVersion, ScalaPlatform.JVM, List.empty.asJava)
        buildTarget.setData(scalaBuildTarget)
        buildTarget.setDataKind(BuildTargetDataKind.SCALA)
      case m: DederProject.JavaModule =>
        val jvmBuildTarget = new JvmBuildTarget()
        jvmBuildTarget.setJavaHome(m.javaHome)
        jvmBuildTarget.setJavaVersion(m.javaVersion)
        buildTarget.setData(jvmBuildTarget)
        buildTarget.setDataKind(BuildTargetDataKind.JVM)
      case _ =>
    }
    buildTarget
  }

  def buildTargetId(module: DederModule): BuildTargetIdentifier =
    BuildTargetIdentifier(
      DederGlobals.projectRootDir.toURI.toString + "#" + module.id
    )

  extension (id: BuildTargetIdentifier) {
    def moduleId: String = id.getUri.split("#").last
  }

  def isTestModule(module: DederModule): Boolean =
    val testModuleTypes =
      Set(ModuleType.JAVA_TEST, ModuleType.SCALA_TEST, ModuleType.SCALA_JS_TEST, ModuleType.SCALA_NATIVE_TEST)
    testModuleTypes.contains(module.`type`)

  def moduleForkEnv(module: DederModule): Map[String, String] = module match {
    case m: DederProject.JavaModule => m.forkEnv.asScala.toMap
    case _                          => Map.empty
  }
}
