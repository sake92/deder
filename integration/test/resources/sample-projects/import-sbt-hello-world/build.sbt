scalaVersion := "3.3.4"
libraryDependencies ++= Seq(
  "com.lihaoyi" %% "os-lib" % "0.10.2",
  "org.scalameta" %% "munit" % "1.0.2" % "it,test"
)
configs(IntegrationTest)
Defaults.itSettings
