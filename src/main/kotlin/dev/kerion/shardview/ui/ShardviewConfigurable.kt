package dev.kerion.shardview.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.CollectionListModel
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.JBColor
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBPasswordField
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.MAX_LINE_LENGTH_WORD_WRAP
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.layout.selectedValueMatches
import com.intellij.util.ui.JBUI
import dev.kerion.shardview.client.SearchClient
import dev.kerion.shardview.client.SearchException
import dev.kerion.shardview.connection.AuthType
import dev.kerion.shardview.connection.Connection
import dev.kerion.shardview.connection.ConnectionStore
import dev.kerion.shardview.connection.hasUserInfo
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.net.URI
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JList

class ShardviewConfigurable : Configurable {
    private val store = ConnectionStore.getInstance()
    private val model = CollectionListModel<Connection>()
    private val secrets = mutableMapOf<String, String?>()
    private lateinit var list: JBList<Connection>

    override fun getDisplayName() = "Shardview"

    override fun createComponent(): JComponent {
        list =
            JBList(model).apply {
                cellRenderer = ConnectionRenderer()
                emptyText.text = "No connections yet"
                emptyText.appendSecondaryText("Add one", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) { edit(null) }
            }
        object : DoubleClickListener() {
            override fun onDoubleClick(event: MouseEvent): Boolean {
                val row = list.locationToIndex(event.point)
                if (row < 0 || list.getCellBounds(row, row)?.contains(event.point) != true) return false
                edit(model.getElementAt(row))
                return true
            }
        }.installOn(list)
        val decorated =
            ToolbarDecorator
                .createDecorator(list)
                .setAddAction { edit(null) }
                .setEditAction { list.selectedValue?.let { edit(it) } }
                .setRemoveAction { list.selectedValue?.let { model.remove(it) } }
                .disableUpDownActions()
                .createPanel()
        return panel {
            row {
                text(
                    "The Elasticsearch and OpenSearch clusters Shardview can read. They appear in the Shardview tool window " +
                        "and, when the IDE's MCP server is on, to the agents connected to it.",
                    maxLineLength = MAX_LINE_LENGTH_WORD_WRAP,
                )
            }
            row { cell(decorated).align(Align.FILL) }.resizableRow()
        }
    }

    private fun edit(original: Connection?) {
        val taken = model.items.map { it.name }.toSet() - setOfNotNull(original?.name)
        val dialog = ConnectionDialog(original, original?.let { secrets[it.name] ?: store.secret(it) }, taken)
        if (!dialog.showAndGet()) return
        val edited = dialog.connection()
        if (original == null) model.add(edited) else model.setElementAt(edited, model.getElementIndex(original))
        list.setSelectedValue(edited, true)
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

private class ConnectionRenderer : ColoredListCellRenderer<Connection>() {
    override fun customizeCellRenderer(
        list: JList<out Connection>,
        value: Connection,
        index: Int,
        selected: Boolean,
        hasFocus: Boolean,
    ) {
        icon = SHARDVIEW_ICON
        append(value.name)
        append("  ${value.url}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
        if (value.auth != AuthType.NONE) append("  ${value.auth.label}", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
    }
}

private class ConnectionDialog(
    original: Connection?,
    secret: String?,
    private val takenNames: Set<String>,
) : DialogWrapper(true) {
    private val name = JBTextField(original?.name.orEmpty())
    private val url = JBTextField(original?.url ?: "http://localhost:9200", URL_COLUMNS)
    private val auth = ComboBox(AuthType.entries.toTypedArray()).apply { selectedItem = original?.auth ?: AuthType.NONE }
    private val username = JBTextField(original?.username.orEmpty())
    private val password = JBPasswordField().apply { text = secret.orEmpty() }
    private val secretLabel = JBLabel()
    private val insecure = JBCheckBox("Do not verify the TLS certificate", original?.insecureTls ?: false)
    private val testResult = JBLabel()
    private var secretAuth = original?.auth?.takeIf { it != AuthType.NONE }

    init {
        title = if (original == null) "Add Connection" else "Edit Connection"
        auth.addActionListener {
            // A password must not end up saved as an API key, or the other way round, in a masked field.
            val chosen = auth.selectedItem as AuthType
            if (chosen != AuthType.NONE) {
                if (secretAuth != null && chosen != secretAuth) password.text = ""
                secretAuth = chosen
            }
            updateFields()
        }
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
    private fun showResult(
        text: String,
        state: TestState,
    ) {
        testResult.text = "<html><body style='width: ${RESULT_WIDTH}px'>${StringUtil.escapeXmlEntities(text)}</body></html>"
        testResult.icon =
            when (state) {
                TestState.RUNNING -> AnimatedIcon.Default.INSTANCE
                TestState.OK -> AllIcons.General.InspectionsOK
                TestState.FAILED -> AllIcons.General.Error
            }
        testResult.foreground = if (state == TestState.FAILED) JBColor.RED else JBUI.CurrentTheme.Label.foreground()
    }

    private fun updateFields() {
        secretLabel.text = if (auth.selectedItem == AuthType.API_KEY) "API key:" else "Password:"
        // The rows that appear need room; the dialog keeps the size it opened with unless asked.
        if (isShowing) ApplicationManager.getApplication().invokeLater({ pack() }, ModalityState.any())
    }

    override fun createCenterPanel(): JComponent =
        panel {
            row("Name:") {
                cell(name)
                    .align(AlignX.FILL)
                    .focused()
                    .validationOnInput { nameError() }
                    .validationOnApply { nameError() }
            }
            row("URL:") {
                cell(url)
                    .align(AlignX.FILL)
                    .comment("For example http://localhost:9200 or https://search.example.com:9243")
                    .validationOnInput { urlError() }
                    .validationOnApply { urlError() }
            }
            separator()
            row("Authentication:") { cell(auth) }
            row("Username:") { cell(username).align(AlignX.FILL) }
                .visibleIf(auth.selectedValueMatches { it == AuthType.BASIC })
            row(secretLabel) { cell(password).align(AlignX.FILL).comment("Kept in the IDE password safe") }
                .visibleIf(auth.selectedValueMatches { it != AuthType.NONE })
            row {
                cell(insecure).comment("Only for a development cluster with a self-signed certificate, on a server you trust")
            }
            separator()
            row {
                cell(
                    JButton("Test Connection").apply {
                        mnemonic = KeyEvent.VK_T
                        addActionListener { test() }
                    },
                )
                cell(testResult)
            }
        }

    private fun nameError(): ValidationInfo? =
        when {
            name.text.isBlank() -> ValidationInfo("Name is required", name)
            name.text.trim() in takenNames -> ValidationInfo("Another connection has this name", name)
            else -> null
        }

    private fun urlError(): ValidationInfo? =
        when {
            hasUserInfo(url.text.trim()) ->
                ValidationInfo("Do not put credentials in the URL; use the username and password fields", url)
            !isHttpUrl(url.text.trim()) -> ValidationInfo("URL must be a valid http:// or https:// address", url)
            else -> null
        }

    private fun test() {
        urlError()?.let {
            showResult(it.message, TestState.FAILED)
            return
        }
        val connection = connection()
        val secret = secret()
        showResult("Testing…", TestState.RUNNING)
        ApplicationManager.getApplication().executeOnPooledThread {
            val (text, state) =
                try {
                    val health = SearchClient(connection, secret).use { it.health() }
                    val cluster = (health["cluster_name"] as? JsonPrimitive)?.contentOrNull
                    val status = (health["status"] as? JsonPrimitive)?.contentOrNull
                    if (cluster == null || status == null) {
                        "The server answered, but not as Elasticsearch or OpenSearch" to TestState.FAILED
                    } else {
                        "Connected to $cluster, status $status" to TestState.OK
                    }
                } catch (e: SearchException) {
                    e.message.orEmpty() to TestState.FAILED
                } catch (
                    @Suppress("TooGenericExceptionCaught") e: RuntimeException,
                ) {
                    // Whatever went wrong, the dialog must stop saying "Testing…".
                    "Test failed: ${e.message ?: e.javaClass.simpleName}" to TestState.FAILED
                }
            ApplicationManager.getApplication().invokeLater({ showResult(text, state) }, ModalityState.any())
        }
    }
}

private enum class TestState { RUNNING, OK, FAILED }

private fun isHttpUrl(text: String): Boolean =
    runCatching { URI(text) }.getOrNull()?.let { it.scheme in setOf("http", "https") && !it.host.isNullOrEmpty() } == true

private const val RESULT_WIDTH = 360
private const val URL_COLUMNS = 40
private val SHARDVIEW_ICON = IconLoader.getIcon("/icons/shardview.svg", ShardviewConfigurable::class.java)
