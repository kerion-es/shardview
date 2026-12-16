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

/** Where connections and their secrets come from: the IDE settings in the plugin, plain values in tests. */
interface ConnectionSource {
    fun connections(): List<Connection>

    /** The password or API key of [connection], or null when it has none. */
    fun secret(connection: Connection): String?

    fun find(name: String): Connection? = connections().firstOrNull { it.name == name }
}
