package ba.sake.deder.core

class DederException(message: String, cause: Throwable = null) extends RuntimeException(message, cause)

class TaskNotFoundException(message: String, cause: Throwable = null) extends DederException(message, cause)

class TaskEvaluationException(message: String, cause: Throwable = null) extends DederException(message, cause)

class TaskLockTimeoutException(message: String, cause: Throwable = null) extends DederException(message, cause)
