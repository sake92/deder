package macros

import scala.quoted.*

object Macros {
  inline def next: Int = ${ nextImpl }
  // runs in the compiler, so it needs the class files of `core`
  def nextImpl(using Quotes): Expr[Int] = Expr(core.Core.number + 1)
}
