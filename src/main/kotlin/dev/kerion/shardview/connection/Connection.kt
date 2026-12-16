package dev.kerion.shardview.connection

enum class AuthType(
    val label: String,
) {
    NONE("None"),
    BASIC("Username and password"),
    API_KEY("API key"),
    ;

    override fun toString(): String = label
}

data class Connection(
    val name: String,
    val url: String,
    val auth: AuthType = AuthType.NONE,
    val username: String = "",
    val insecureTls: Boolean = false,
)

private val USER_INFO = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*://)[^/?#]*@")

fun hasUserInfo(url: String): Boolean = USER_INFO.containsMatchIn(url)

/** Credentials typed into a URL never authenticate (the client ignores them), so they are dropped rather than kept in plain text. */
fun stripUserInfo(url: String): String = USER_INFO.replaceFirst(url, "$1")

/** Where connections and their secrets come from: the IDE settings in the plugin, plain values in tests. */
interface ConnectionSource {
    fun connections(): List<Connection>

    /** The password or API key of [connection], or null when it has none. */
    fun secret(connection: Connection): String?

    fun find(name: String): Connection? = connections().firstOrNull { it.name == name }
}
