package dev.kerion.shardview.connection

import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.util.xmlb.annotations.XCollection

/** Connections live in shardview.xml; their passwords and API keys only in the IDE password safe. */
@Service(Service.Level.APP)
@State(name = "Shardview", storages = [Storage("shardview.xml")])
class ConnectionStore :
    PersistentStateComponent<ConnectionStore.StoreState>,
    ConnectionSource {
    class ConnectionBean {
        var name: String = ""
        var url: String = ""
        var auth: String = AuthType.NONE.name
        var username: String = ""
        var insecureTls: Boolean = false
    }

    class StoreState {
        @XCollection
        var connections: MutableList<ConnectionBean> = mutableListOf()
    }

    @Volatile
    private var state = StoreState()

    override fun getState(): StoreState = state

    override fun loadState(state: StoreState) {
        this.state = state
    }

    override fun connections(): List<Connection> =
        state.connections.map {
            Connection(
                name = it.name,
                url = stripUserInfo(it.url),
                auth = AuthType.entries.firstOrNull { type -> type.name == it.auth } ?: AuthType.NONE,
                username = it.username,
                insecureTls = it.insecureTls,
            )
        }

    override fun secret(connection: Connection): String? =
        if (connection.auth == AuthType.NONE) null else PasswordSafe.instance.getPassword(attributes(connection.name))

    /** Replaces every connection; [secrets] holds the secret typed for each name, absent when unchanged. */
    fun replaceAll(
        connections: List<Connection>,
        secrets: Map<String, String?>,
    ) {
        val removed = connections().map { it.name }.toSet() - connections.map { it.name }.toSet()
        removed.forEach { PasswordSafe.instance.set(attributes(it), null) }
        secrets.forEach { (name, secret) -> PasswordSafe.instance.set(attributes(name), secret?.let { Credentials(name, it) }) }
        state =
            StoreState().apply {
                this.connections =
                    connections
                        .map {
                            ConnectionBean().apply {
                                name = it.name
                                url = it.url
                                auth = it.auth.name
                                username = it.username
                                insecureTls = it.insecureTls
                            }
                        }.toMutableList()
            }
    }

    companion object {
        fun getInstance(): ConnectionStore = service()

        private fun attributes(name: String) = CredentialAttributes(generateServiceName("Shardview", name))
    }
}
