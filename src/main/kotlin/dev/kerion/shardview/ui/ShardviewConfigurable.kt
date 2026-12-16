package dev.kerion.shardview.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.CollectionListModel
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBPasswordField
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import dev.kerion.shardview.client.SearchClient
import dev.kerion.shardview.client.SearchException
import dev.kerion.shardview.connection.AuthType
import dev.kerion.shardview.connection.Connection
import dev.kerion.shardview.connection.ConnectionStore
import dev.kerion.shardview.connection.hasUserInfo
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import javax.swing.JButton
import javax.swing.JComponent

class ShardviewConfigurable : Configurable {
    private val store = ConnectionStore.getInstance()
    private val model = CollectionListModel<Connection>()
    private val secrets = mutableMapOf<String, String?>()

    override fun getDisplayName() = "Shardview"

    override fun createComponent(): JComponent {
        val list =
            JBList(model).apply {
                cellRenderer = SimpleListCellRenderer.create("") { "${it.name}  —  ${it.url}" }
                emptyText.text = "No connections"
            }
        return ToolbarDecorator
            .createDecorator(list)
            .setAddAction { edit(null) }
            .setEditAction { list.selectedValue?.let { edit(it) } }
            .setRemoveAction { list.selectedValue?.let { model.remove(it) } }
            .createPanel()
    }

    private fun edit(original: Connection?) {
        val taken = model.items.map { it.name }.toSet() - setOfNotNull(original?.name)
        val dialog = ConnectionDialog(original, original?.let { secrets[it.name] ?: store.secret(it) }, taken)
        if (!dialog.showAndGet()) return
        val edited = dialog.connection()
        if (original == null) model.add(edited) else model.setElementAt(edited, model.getElementIndex(original))
        if (original != null && original.name != edited.name) secrets[original.name] = null
        secrets[edited.name] = dialog.secret()
    }

    override fun isModified() = model.items != store.connections() || secrets.isNotEmpty()

    override fun apply() {
        store.replaceAll(model.items, secrets.filterKeys { name -> model.items.any { it.name == name } })
        secrets.clear()
    }

    override fun reset() {
        model.replaceAll(store.connections())
        secrets.clear()
    }
}

private class ConnectionDialog(
    original: Connection?,
    secret: String?,
    private val takenNames: Set<String>,
) : DialogWrapper(true) {
    private val name = JBTextField(original?.name.orEmpty())
    private val url = JBTextField(original?.url ?: "http://localhost:9200")
    private val auth = ComboBox(AuthType.entries.toTypedArray()).apply { selectedItem = original?.auth ?: AuthType.NONE }
    private val username = JBTextField(original?.username.orEmpty())
    private val password = JBPasswordField().apply { text = secret.orEmpty() }
    private val insecure = JBCheckBox("Do not verify the TLS certificate", original?.insecureTls ?: false)
    private val testResult = JBLabel()

    init {
        title = if (original == null) "Add Connection" else "Edit Connection"
        auth.addActionListener { updateFields() }
        updateFields()
        init()
    }

    fun connection() =
        Connection(
            name = name.text.trim(),
            url = url.text.trim(),
            auth = auth.selectedItem as AuthType,
            username = if (auth.selectedItem == AuthType.BASIC) username.text.trim() else "",
            insecureTls = insecure.isSelected,
        )

    fun secret(): String? = if (auth.selectedItem == AuthType.NONE) null else String(password.password)

    // A long failure message must wrap, not stretch the dialog.
    private fun showResult(text: String) {
        testResult.text = "<html><body style='width: ${RESULT_WIDTH}px'>${StringUtil.escapeXmlEntities(text)}</body></html>"
    }

    private fun updateFields() {
        username.isEnabled = auth.selectedItem == AuthType.BASIC
        password.isEnabled = auth.selectedItem != AuthType.NONE
    }

    override fun createCenterPanel(): JComponent =
        panel {
            row("Name:") { cell(name).align(AlignX.FILL) }
            row("URL:") { cell(url).align(AlignX.FILL) }
            row("Authentication:") { cell(auth) }
            row("Username:") { cell(username).align(AlignX.FILL) }
            row("Password or API key:") { cell(password).align(AlignX.FILL) }
            row { cell(insecure) }
            row {
                cell(JButton("Test Connection").apply { addActionListener { test() } })
                cell(testResult)
            }
        }

    override fun doValidate(): ValidationInfo? =
        when {
            name.text.isBlank() -> ValidationInfo("Name is required", name)
            name.text.trim() in takenNames -> ValidationInfo("Another connection has this name", name)
            hasUserInfo(url.text.trim()) ->
                ValidationInfo("Do not put credentials in the URL; use the username and password fields", url)
            !isHttpUrl(url.text.trim()) -> ValidationInfo("URL must be a valid http:// or https:// address", url)
            else -> null
        }

    private fun test() {
        val connection = connection()
        val secret = secret()
        showResult("Testing…")
        ApplicationManager.getApplication().executeOnPooledThread {
            val text =
                try {
                    val health = SearchClient(connection, secret).use { it.health() }
                    "OK: cluster ${health["cluster_name"]?.jsonPrimitive?.content}, status ${health["status"]?.jsonPrimitive?.content}"
                } catch (e: SearchException) {
                    e.message.orEmpty()
                }
            ApplicationManager.getApplication().invokeLater({ showResult(text) }, ModalityState.any())
        }
    }
}

private fun isHttpUrl(text: String): Boolean =
    runCatching { URI(text) }.getOrNull()?.let { it.scheme in setOf("http", "https") && !it.host.isNullOrEmpty() } == true

private const val RESULT_WIDTH = 360
