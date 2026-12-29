package processor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.util.Set;
import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.TypeElement;
import naming.Naming;

/** Generates a class with a greeting. */
@SupportedAnnotationTypes("*")
public class HelloProcessor extends AbstractProcessor {
  private boolean generated = false;

  @Override
  public SourceVersion getSupportedSourceVersion() {
    return SourceVersion.latestSupported();
  }

  @Override
  public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
    if (generated) return false;
    generated = true;
    String name = Naming.generatedName();
    try (Writer writer = processingEnv.getFiler().createSourceFile("app." + name).openWriter()) {
      writer.write("package app; class " + name + " { static final String GREETING = \"hello v1\"; }");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return false;
  }
}
