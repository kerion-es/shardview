package dev.kerion.shardview.client

/** A request that failed; [message] is written for whoever reads it, a person or an agent. */
open class SearchException(
    message: String,
    val status: Int? = null,
    val errorType: String? = null,
    cause: Throwable? = null,
) : Exception(message, cause)

/** The response passed the byte limit; each tool adds the advice that fits what it can do. */
class ResponseTooLarge(
    limit: Int,
) : SearchException("The response is larger than $limit bytes.")
