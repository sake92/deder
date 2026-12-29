package ba.sake.deder.cli

import ba.sake.tupson.*
import ba.sake.deder.core.LogLevel

class CliClientSocketWriterSuite extends munit.FunSuite {

  test("splitChunks reassembles to the original text, only the last chunk is final") {
    val text = "a" * 25 + "b" * 10
    val chunks = CliClientSocketWriter.splitChunks(text, 10)
    assertEquals(chunks.map(_._1).mkString, text)
    assertEquals(chunks.map(_._2), Seq(false, false, false, true))
    assert(chunks.forall(_._1.length <= 10))
  }

  test("splitChunks never splits a surrogate pair") {
    val emoji = "😀" // 😀, 2 UTF-16 chars
    val text = "abc" + emoji + "def"
    val chunks = CliClientSocketWriter.splitChunks(text, 4) // boundary would fall inside the emoji
    assertEquals(chunks.map(_._1).mkString, text)
    chunks.foreach { case (c, _) =>
      assert(!Character.isHighSurrogate(c.last), s"chunk '$c' ends with a high surrogate")
    }
  }

  test("splitChunks of exactly maxSize gives a single final chunk") {
    assertEquals(CliClientSocketWriter.splitChunks("abcd", 4), Seq("abcd" -> true))
  }

  test("Output/Log without 'partial' field parse as non-partial (old server compat)") {
    assertEquals("""{"@type":"Output","text":"x"}""".parseJson[CliServerMessage], CliServerMessage.Output("x"))
    assertEquals(
      """{"@type":"Log","text":"x","level":"INFO"}""".parseJson[CliServerMessage],
      CliServerMessage.Log("x", LogLevel.INFO)
    )
  }
}
