package ba.sake.deder.testing

import javax.xml.parsers.DocumentBuilderFactory

class JUnitXmlReportWriterSuite extends munit.FunSuite {

  test("writes one JUnit XML file per suite") {
    val reportDir = os.temp.dir(prefix = "deder-junit-xml-")
    try {
      val results = DederTestResults(
        total = 3,
        passed = 1,
        failed = 1,
        errors = 0,
        skipped = 1,
        duration = 35,
        failedTestNames = Seq("demo.FailingSuite#fails"),
        suites = Seq(
          DederTestSuiteReport(
            name = "demo.FailingSuite",
            testCases = Seq(
              DederTestCaseReport("passes", "demo.FailingSuite", DederTestStatus.Success, 10),
              DederTestCaseReport(
                "fails",
                "demo.FailingSuite",
                DederTestStatus.Failure,
                20,
                Some(DederTestFailure(Some("boom"), Some("stacktrace")))
              )
            ),
            duration = 30,
            systemOut = Some("hello from suite")
          ),
          DederTestSuiteReport(
            name = "demo.SkippedSuite",
            testCases = Seq(
              DederTestCaseReport("skipped", "demo.SkippedSuite", DederTestStatus.Skipped, 5)
            ),
            duration = 5
          )
        )
      )

      JUnitXmlReportWriter.writeReports(results, reportDir)

      val files = os.list(reportDir).map(_.last).sorted
      assertEquals(files, Seq("TEST-demo.FailingSuite.xml", "TEST-demo.SkippedSuite.xml"))

      val doc = secureDocumentBuilder().parse((reportDir / files.head).toIO)
      val suite = doc.getDocumentElement
      assertEquals(suite.getTagName, "testsuite")
      assertEquals(suite.getAttribute("tests"), "2")
      assertEquals(suite.getAttribute("failures"), "1")
      assertEquals(suite.getAttribute("errors"), "0")
      assertEquals(suite.getAttribute("skipped"), "0")
      assertEquals(doc.getElementsByTagName("failure").item(0).getAttributes.getNamedItem("message").getNodeValue, "boom")
      assertEquals(doc.getElementsByTagName("system-out").item(0).getTextContent, "hello from suite")
    } finally {
      os.remove.all(reportDir)
    }
  }

  test("output with colors, control characters and CDATA ends gives valid XML") {
    val output = "\u001b[32mgreen\u001b[0m a ]]> b \u0001 \u001b]8;;http://x\u0007link\u001b]8;;\u0007\n\tčž😀"
    val expected = "green a ]]> b \uFFFD link\n\tčž😀"
    val reportDir = os.temp.dir(prefix = "deder-junit-xml-")
    try {
      val failure = DederTestFailure(Some("\u001b[31mred\u001b[0m message"), Some(output))
      val suite = DederTestSuiteReport(
        name = "demo.ColorSuite",
        testCases = Seq(DederTestCaseReport("fails", "demo.ColorSuite", DederTestStatus.Failure, 1, Some(failure))),
        duration = 1,
        systemOut = Some(output),
        systemErr = Some(output)
      )
      val results = DederTestResults(
        total = 1,
        passed = 0,
        failed = 1,
        errors = 0,
        skipped = 0,
        duration = 1,
        suites = Seq(suite)
      )

      JUnitXmlReportWriter.writeReports(results, reportDir)

      val doc = secureDocumentBuilder().parse((reportDir / "TEST-demo.ColorSuite.xml").toIO)
      def element(name: String) = doc.getElementsByTagName(name).item(0)
      assertEquals(element("failure").getAttributes.getNamedItem("message").getNodeValue, "red message")
      for name <- Seq("failure", "system-out", "system-err") do assertEquals(element(name).getTextContent, expected)
    } finally {
      os.remove.all(reportDir)
    }
  }

  private def secureDocumentBuilder() = {
    val factory = DocumentBuilderFactory.newInstance()
    factory.setFeature(javax.xml.XMLConstants.FEATURE_SECURE_PROCESSING, true)
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    factory.setFeature("http://xml.org/sax/features/external-general-entities", false)
    factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
    factory.setXIncludeAware(false)
    factory.setExpandEntityReferences(false)
    factory.newDocumentBuilder()
  }
}
