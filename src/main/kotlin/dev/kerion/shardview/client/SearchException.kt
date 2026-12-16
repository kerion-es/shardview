package dev.kerion.shardview.client

/** A request that failed; [message] is written for whoever reads it, a person or an agent. */
open class SearchException(
    message: String,
    val status: Int? = null,
    val errorType: String? = null,
    cause: Throwable? = null,
) : Exception(message, cause)
