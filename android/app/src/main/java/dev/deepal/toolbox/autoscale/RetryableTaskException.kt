package dev.deepal.toolbox.autoscale

import java.io.IOException

/** A task transition or pre-write focus race that can be retried without unsafe mutation. */
internal class RetryableTaskException(message: String) : IOException(message)
