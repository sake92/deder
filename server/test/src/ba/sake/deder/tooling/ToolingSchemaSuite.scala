package ba.sake.deder.tooling

import ba.sake.deder.RepoRoot
import ba.sake.tupson.{*, given}
import ba.sake.ekser.RpcContext
import ba.sake.deder.core.ServerNotification
import ba.sake.deder.tooling.generated.servers.ToolingServer

/** tooling-protocol/openrpc.json defines the Deder Tooling Protocol; the models, client and routes are generated from
  * it. These tests keep the document consistent, and the generated code in step with it.
  */
class ToolingSchemaSuite extends munit.FunSuite {

  private val document: Json.Obj = os.read(RepoRoot.path / "tooling-protocol" / "openrpc.json").parseJson[Json] match {
    case obj: Json.Obj => obj
    case _             => fail("openrpc.json is not a JSON object")
  }

  private def obj(json: Option[Json], what: String): Json.Obj = json match {
    case Some(o: Json.Obj) => o
    case _                 => fail(s"$what is not a JSON object")
  }

  private val components: Json.Obj = obj(field(document, "components"), "components")

  private val schemas: Map[String, Json.Obj] = obj(field(components, "schemas"), "components.schemas") match {
    case Json.Obj(fields) => fields.toMap.map((name, s) => name -> obj(Some(s), s"schema $name"))
  }

  private val methods: Map[String, Json.Obj] = field(document, "methods") match {
    case Some(Json.Arr(items)) =>
      items.map { m =>
        val method = obj(Some(m), "method")
        field(method, "name").collect { case Json.Str(n) => n }.getOrElse(fail("method without name")) -> method
      }.toMap
    case _ => fail("openrpc.json has no methods")
  }

  private def field(obj: Json.Obj, name: String): Option[Json] = obj match {
    case Json.Obj(fields) => fields.get(name)
  }

  private def strings(json: Option[Json]): Seq[String] = json match {
    case Some(Json.Arr(items)) => items.collect { case Json.Str(s) => s }
    case _                     => Seq.empty
  }

  private def schema(name: String): Json.Obj =
    schemas.getOrElse(name, fail(s"no schema $name in openrpc.json"))

  private def properties(name: String): Map[String, Json] = field(schema(name), "properties") match {
    case Some(Json.Obj(props)) => props.toMap
    case _                     => fail(s"schema $name has no properties")
  }

  test("every object schema lists all its properties as required; optional ones are nullable, arrays never") {
    val objectSchemas = schemas.filter((_, s) => field(s, "type").contains(Json.Str("object")))
    assert(objectSchemas.nonEmpty)
    for (name, s) <- objectSchemas do
      val props = properties(name)
      assertEquals(strings(field(s, "required")).toSet, props.keySet, s"required of $name")
      for (prop, p) <- props do
        val isNullableArray = p match {
          case Json.Obj(fs) => strings(fs.get("type")).toSet == Set("array", "null")
          case _            => false
        }
        assert(!isNullableArray, s"$name.$prop: arrays are never null")
  }

  test("every $ref points to a schema or an error") {
    val refPattern = """"\$ref"\s*:\s*"([^"]+)"""".r
    val errors = obj(field(components, "errors"), "components.errors") match {
      case Json.Obj(fields) => fields.keySet.toSet
    }
    for m <- refPattern.findAllMatchIn((document: Json).toJson()) do
      m.group(1) match {
        case s"#/components/schemas/$name" => assert(schemas.contains(name), s"missing schema $name")
        case s"#/components/errors/$name"  => assert(errors.contains(name), s"missing error $name")
        case other                         => fail(s"$other is not a local schema or error ref")
      }
  }

  test("every method has a route, and the routes are generated from this document") {
    given RpcContext = RpcContext("", None)
    val routes = ToolingServer(null).routes.definition
    for method <- methods.keys do assert(routes.isDefinedAt(method), s"no route for $method: regenerate")
  }

  test("the server's log levels are in the schema") {
    val levels = strings(field(schema("LogLevel"), "enum"))
    for level <- ServerNotification.LogLevel.values do assert(levels.contains(level.toString), s"LogLevel $level")
  }
}
