package ba.sake.deder.bsp

import java.util.List as JList
import scala.jdk.CollectionConverters.*
import com.google.gson.{Gson, JsonElement}
import ch.epfl.scala.bsp4j.*

/** What the client chose to run or test, sent in the `data` field of the request. */
object BspSelections {

  case class MainClass(className: String, arguments: Seq[String], jvmOptions: Seq[String], env: Map[String, String])

  /** @param perTarget
    *   test selectors of the listed targets, None if the client didn't choose any
    */
  case class Tests(perTarget: Option[BuildTargetIdentifier => Option[Seq[String]]]) {

    /** Empty selectors mean all tests of the target. None if the client chose only tests of other targets. */
    def selectorsFor(target: BuildTargetIdentifier): Option[Seq[String]] =
      perTarget.fold(Some(Seq.empty))(_(target))
  }

  private val gson = Gson()

  def seq(list: JList[String]): Seq[String] =
    Option(list).map(_.asScala.toSeq).getOrElse(Seq.empty)

  def mainClass(params: RunParams): Option[MainClass] =
    params.getDataKind match {
      case RunParamsDataKind.SCALA_MAIN_CLASS =>
        parse(params.getData, classOf[ScalaMainClass]).filter(_.getClassName != null).map { main =>
          val env = seq(main.getEnvironmentVariables).map(_.split("=", 2)).collect { case Array(k, v) => k -> v }
          MainClass(main.getClassName, seq(main.getArguments), seq(main.getJvmOptions), env.toMap)
        }
      case _ => None
    }

  def tests(params: TestParams): Tests = {
    val perTarget: Option[BuildTargetIdentifier => Option[Seq[String]]] = params.getDataKind match {
      case TestParamsDataKind.SCALA_TEST =>
        parse(params.getData, classOf[ScalaTestParams])
          .flatMap(p => Option(p.getTestClasses))
          .map(_.asScala.toSeq)
          .filter(_.nonEmpty)
          .map { items => target =>
            items.filter(_.getTarget == target) match {
              case Seq()    => None
              case selected => Some(selected.flatMap(item => seq(item.getClasses)))
            }
          }
      case TestParamsDataKind.SCALA_TEST_SUITES =>
        parse(params.getData, classOf[Array[String]]).filter(_.nonEmpty).map(suites => _ => Some(suites.toSeq))
      case TestParamsDataKind.SCALA_TEST_SUITES_SELECTION =>
        parse(params.getData, classOf[ScalaTestSuites])
          .flatMap(p => Option(p.getSuites))
          .map(_.asScala.toSeq)
          .filter(_.nonEmpty)
          .map { suites =>
            val selectors = suites.flatMap { suite =>
              seq(suite.getTests) match {
                case Seq() => Seq(suite.getClassName)
                case tests => tests.map(test => s"${suite.getClassName}#${test}")
              }
            }
            _ => Some(selectors)
          }
      case _ => None
    }
    Tests(perTarget)
  }

  private def parse[T](data: Any, cls: Class[T]): Option[T] = data match {
    case null              => None
    case json: JsonElement => Option(gson.fromJson(json, cls))
    case other             => Option(gson.fromJson(gson.toJsonTree(other), cls))
  }
}
