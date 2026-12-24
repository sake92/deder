package ba.sake.deder.zinc

import java.io.StringWriter
import java.util.Locale
import javax.tools.{DiagnosticCollector, JavaCompiler, JavaFileObject, ToolProvider}
import scala.jdk.CollectionConverters.*

class ProcessorIsolatingJavaCompilerSuite extends munit.FunSuite {

  private val javac = ToolProvider.getSystemJavaCompiler
  private val isolatedJavac = ProcessorIsolatingJavaCompiler(javac)

  private val serverClass = "ba.sake.deder.zinc.ZincCompiler"
  private val javacClass = "com.sun.source.util.Trees"

  // reports which classes it can see
  private val processorSource =
    s"""package probe;
       |import java.util.Set;
       |import javax.annotation.processing.*;
       |import javax.lang.model.SourceVersion;
       |import javax.lang.model.element.TypeElement;
       |import javax.tools.Diagnostic;
       |@SupportedAnnotationTypes("*")
       |public class Probe extends AbstractProcessor {
       |  @Override public SourceVersion getSupportedSourceVersion() { return SourceVersion.latest(); }
       |  @Override public void init(ProcessingEnvironment env) {
       |    super.init(env);
       |    for (String name : new String[] {"$serverClass", "$javacClass"}) {
       |      boolean visible;
       |      try { Class.forName(name, false, Probe.class.getClassLoader()); visible = true; }
       |      catch (ClassNotFoundException e) { visible = false; }
       |      env.getMessager().printMessage(Diagnostic.Kind.NOTE, "visible " + name + "=" + visible);
       |    }
       |    com.sun.source.util.Trees.instance(env);
       |  }
       |  @Override public boolean process(Set<? extends TypeElement> types, RoundEnvironment round) { return false; }
       |}
       |""".stripMargin

  private val tempDir = FunFixture[os.Path](
    setup = _ => os.temp.dir(prefix = "deder-processor-isolation"),
    teardown = os.remove.all(_)
  )

  tempDir.test("plain javac shows the server's classes to processors") { dir =>
    val messages = compileWithProbe(javac, dir, "-processorpath")
    assert(messages.contains(s"visible $serverClass=true"), messages)
  }

  Seq("-processorpath", "-classpath").foreach { pathOption =>
    tempDir.test(s"processors on $pathOption see javac's classes, but not the server's") { dir =>
      val messages = compileWithProbe(isolatedJavac, dir, pathOption)
      assert(messages.contains(s"visible $serverClass=false"), messages)
      assert(messages.contains(s"visible $javacClass=true"), messages)
    }
  }

  private def compileWithProbe(compiler: JavaCompiler, dir: os.Path, pathOption: String): Seq[String] = {
    val processorDir = dir / "processor"
    val processorFile = dir / "Probe.java"
    os.makeDir.all(processorDir)
    os.write(processorFile, processorSource)
    compile(javac, processorFile, Seq("-proc:none", "-d", processorDir.toString))

    val outDir = dir / "out"
    val sourceFile = dir / "A.java"
    os.makeDir.all(outDir)
    os.write(sourceFile, "class A {}")
    val options = Seq(pathOption, processorDir.toString, "-processor", "probe.Probe", "-d", outDir.toString)
    compile(compiler, sourceFile, options)
  }

  private def compile(compiler: JavaCompiler, source: os.Path, options: Seq[String]): Seq[String] = {
    val diagnostics = DiagnosticCollector[JavaFileObject]()
    val fileManager = compiler.getStandardFileManager(diagnostics, null, null)
    try {
      val units = fileManager.getJavaFileObjects(source.toNIO)
      val out = StringWriter()
      val success = compiler.getTask(out, fileManager, diagnostics, options.asJava, null, units).call()
      val messages = diagnostics.getDiagnostics.asScala.toSeq.map(_.getMessage(Locale.ROOT))
      assert(success, s"$messages $out")
      messages
    } finally fileManager.close()
  }
}
