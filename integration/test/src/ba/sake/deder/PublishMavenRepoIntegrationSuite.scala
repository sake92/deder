package ba.sake.deder

import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters.*
import com.sun.net.httpserver.HttpServer
import ba.sake.tupson.*
import ba.sake.deder.publish.PomSettings
import ba.sake.deder.core.MultiModuleResults

class PublishMavenRepoIntegrationSuite extends BaseIntegrationSuite {

  test("publish returns the published groupId/artifactId/version as JSON") {
    val uploadedPaths = ConcurrentLinkedQueue[String]()
    val repoServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    repoServer.createContext(
      "/",
      exchange => {
        exchange.getRequestBody.readAllBytes()
        // an empty repository: nothing to download (e.g. the existing maven-metadata.xml), every upload accepted
        if exchange.getRequestMethod == "PUT" then {
          uploadedPaths.add(exchange.getRequestURI.getPath)
          exchange.sendResponseHeaders(201, -1)
        } else exchange.sendResponseHeaders(404, -1)
        exchange.close()
      }
    )
    repoServer.start()
    try {
      withTestProject("sample-projects/publish-maven-repo") { projectPath =>
        val repoUrl = s"http://127.0.0.1:${repoServer.getAddress.getPort}"
        val pklFile = projectPath / "deder.pkl"
        os.write.over(pklFile, os.read(pklFile).replace("REPO_URL_PLACEHOLDER", repoUrl))

        val env = Map("DEDER_TEST_REPO_USERNAME" -> "user", "DEDER_TEST_REPO_PASSWORD" -> "pass")
        val result = executeDederCommandWithEnv(
          projectPath,
          env,
          "exec",
          "-m",
          "lib1",
          "-t",
          "publish",
          "--format",
          "json"
        )
        assertEquals(result.exitCode, 0, s"publish failed: ${result.err.text()}")

        val json = result.out.text().parseJson[MultiModuleResults[Option[PomSettings]]]
        assertEquals(json.results, Map("lib1" -> Some(PomSettings("com.example", "lib1_3", "1.2.3"))))

        // the returned coordinates match what was actually uploaded
        assert(
          uploadedPaths.asScala.exists(_ == "/com/example/lib1_3/1.2.3/lib1_3-1.2.3.pom"),
          s"POM not uploaded, got: ${uploadedPaths.asScala.toSeq.sorted}"
        )
        // like `mvn deploy`: repositories such as Nexus 3 do not generate the metadata themselves
        assert(
          uploadedPaths.asScala.exists(_ == "/com/example/lib1_3/maven-metadata.xml"),
          s"maven-metadata.xml not uploaded, got: ${uploadedPaths.asScala.toSeq.sorted}"
        )
      }
    } finally repoServer.stop(0)
  }
}
