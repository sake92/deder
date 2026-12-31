import scala.scalanative.unsafe.*

@main def cliMain() =
  println("Hello from Scala Native!")
  // `alloc` is a macro in the nativelib
  Zone.acquire { implicit z =>
    val number = alloc[CInt](1)
    !number = 42
    println(s"Allocated ${!number}")
  }
