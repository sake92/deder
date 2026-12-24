package ba.sake.deder.zinc

/** A cached value with resources that must stay open while the value is in use, also after the cache evicted it. E.g. a
  * compile can take longer than the cache keeps an entry that isn't accessed.
  */
private[zinc] class ClosedWhenUnused[T](value: T, close: T => Unit) {

  private var users = 0
  private var evicted = false

  /** None if it is closed already. */
  def use[R](f: T => R): Option[R] =
    Option.when(acquire()) {
      try f(value)
      finally release()
    }

  /** Closes the value, or lets its last user do it. */
  def evict(): Unit = {
    val closeNow = synchronized {
      val isFirst = !evicted
      evicted = true
      isFirst && users == 0
    }
    if closeNow then close(value)
  }

  private def acquire(): Boolean = synchronized {
    val isOpen = !evicted || users > 0
    if isOpen then users += 1
    isOpen
  }

  private def release(): Unit = {
    val closeNow = synchronized {
      users -= 1
      evicted && users == 0
    }
    if closeNow then close(value)
  }
}
