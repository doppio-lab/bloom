package lab.doppio.bloom.agents

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxyUtil
import ch.qos.logback.core.AppenderBase
import org.slf4j.LoggerFactory
import java.util.concurrent.CopyOnWriteArrayList

/** Everything logged by Bloom and its libraries while it is open, stack traces included. */
class LoggedLines : AutoCloseable {
    private val lines = CopyOnWriteArrayList<String>()
    private val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
    private val appender = object : AppenderBase<ILoggingEvent>() {
        override fun append(event: ILoggingEvent) {
            lines += "${event.level} ${event.loggerName} ${event.formattedMessage} ${event.throwableProxy?.let(ThrowableProxyUtil::asString).orEmpty()}"
        }
    }

    init {
        appender.start()
        root.addAppender(appender)
    }

    val text: String get() = lines.joinToString("\n")

    override fun close() { root.detachAppender(appender) }
}
