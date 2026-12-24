package ba.sake.deder.zinc

import javax.tools.{SimpleJavaFileObject, ToolProvider}
import java.net.URI
import scala.jdk.CollectionConverters.*

class CancellableJavacSuite extends munit.FunSuite {

  private def compile(sourcesCount: Int, checkCancelled: os.Path => Unit): Either[Throwable, Set[String]] = {
    val dir = os.temp.dir(prefix = "deder-cancellable-javac")
    try {
      val sources = (1 to sourcesCount).map { i =>
        new SimpleJavaFileObject(URI.create(s"string:///A$i.java"), javax.tools.JavaFileObject.Kind.SOURCE) {
          override def getCharContent(ignoreEncodingErrors: Boolean): CharSequence = s"class A$i {}"
        }
      }
      val javac = CancellableJavac(ToolProvider.getSystemJavaCompiler, () => checkCancelled(dir))
      val options = Seq("-proc:none", "-d", dir.toString).asJava
      try {
        assert(javac.getTask(null, null, null, options, null, sources.asJava).call())
        Right(os.list(dir).map(_.last).toSet)
      } catch { case e: RuntimeException => Left(e) }
    } finally os.remove.all(dir)
  }

  test("compiles everything when not cancelled") {
    assertEquals(compile(3, _ => ()), Right(Set("A1.class", "A2.class", "A3.class")))
  }

  test("stops in the middle of writing classes when cancelled") {
    var written = 0
    val result = compile(
      50,
      dir => {
        written = os.list(dir).size
        if written >= 5 then throw IllegalStateException("cancelled")
      }
    )
    assertEquals(result.left.toOption.map(_.getCause.getMessage), Some("cancelled"))
    assertEquals(written, 5)
  }
}
