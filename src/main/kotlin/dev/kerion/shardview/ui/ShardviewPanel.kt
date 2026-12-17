package dev.kerion.shardview.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.EditorTextField
import com.intellij.ui.JBSplitter
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import dev.kerion.shardview.client.IndexInfo
import dev.kerion.shardview.client.SearchClient
import dev.kerion.shardview.client.SearchException
import dev.kerion.shardview.connection.Connection
import dev.kerion.shardview.connection.ConnectionSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.event.MouseEvent
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import javax.swing.table.AbstractTableModel
import javax.swing.table.JTableHeader

class ShardviewPanel(
    private val project: Project,
    private val source: ConnectionSource,
    private val parent: Disposable,
) : JPanel(BorderLayout()) {
    private val connections = ComboBox<Connection>()
    private val status = JBLabel()
    private val indices = IndexTableModel()
    private val table = JBTable(indices)
    private val mapping = jsonEditor(viewer = true)
    private val query = jsonEditor(viewer = false).apply { text = DEFAULT_QUERY }
    private val result = jsonEditor(viewer = true)

    // Results of a request are dropped when a newer one of the same kind has started.
    private var generation = 0
    private var rebuilding = false

    init {
        connections.renderer =
            SimpleListCellRenderer.create { label, connection, _ ->
                label.text = connection?.name.orEmpty()
            }
        connections.addActionListener { if (!rebuilding) loadIndices() }
        table.tableHeader =
            object : JTableHeader(table.columnModel) {
                override fun getToolTipText(event: MouseEvent): String? = DOCS_TIP.takeIf { columnAtPoint(event.point) == DOCS_COLUMN }
            }
        table.selectionModel.selectionMode = ListSelectionModel.SINGLE_SELECTION
        table.selectionModel.addListSelectionListener { if (!it.valueIsAdjusting) loadMapping() }

        val top =
            JPanel(FlowLayout(FlowLayout.LEFT)).apply {
                add(connections)
                add(button("Refresh", AllIcons.Actions.Refresh) { reloadConnections() })
                add(button("Settings", AllIcons.General.Settings) { openSettings() })
                add(status)
            }
        val console =
            JPanel(BorderLayout()).apply {
                add(
                    JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(button("Run", AllIcons.Actions.Execute) { runSearch() }) },
                    BorderLayout.NORTH,
                )
                add(
                    JBSplitter(true, CONSOLE_SPLIT).apply {
                        firstComponent = query
                        secondComponent = result
                    },
                    BorderLayout.CENTER,
                )
            }
        val tabs =
            JBTabbedPane().apply {
                addTab("Mapping", mapping)
                addTab("Console", console)
            }
        // The editors' minimum height would otherwise cap the table at a row or two in a default-size tool window.
        tabs.minimumSize = Dimension(0, MIN_TABS_HEIGHT)
        add(top, BorderLayout.NORTH)
        add(
            JBSplitter(true, INDICES_SPLIT).apply {
                firstComponent = JBScrollPane(table)
                secondComponent = tabs
            },
            BorderLayout.CENTER,
        )
        border = JBUI.Borders.empty()
        reloadConnections()
    }

    fun reloadConnections() {
        val selected = (connections.selectedItem as? Connection)?.name
        rebuilding = true
        try {
            connections.removeAllItems()
            source.connections().forEach { connections.addItem(it) }
            source.connections().firstOrNull { it.name == selected }?.let { connections.selectedItem = it }
        } finally {
            rebuilding = false
        }
        if (connections.itemCount == 0) status.text = "No connections yet: add one in Settings."
        loadIndices()
    }

    // Whatever was on screen belongs to the previous connection, and a failed load must not leave it behind.
    private fun clearAll() {
        generation++
        indices.set(emptyList())
        mapping.text = ""
        result.text = ""
    }

    private fun loadIndices() {
        clearAll()
        if (connections.selectedItem !is Connection) return
        background("Loading indices…", { it.indices() }) { list ->
            indices.set(list)
            status.text = "${list.size} indices"
        }
    }

    private fun loadMapping() {
        mapping.text = ""
        val index = selectedIndex() ?: return
        background("Loading mapping of $index…", { it.mapping(index) }) {
            mapping.text = pretty(it)
            status.text = index
        }
    }

    private fun runSearch() {
        result.text = ""
        val index = selectedIndex() ?: return run { status.text = "Choose an index first." }
        val body =
            runCatching { Json.parseToJsonElement(query.text) as JsonObject }.getOrElse {
                status.text = "The query must be a JSON object."
                return
            }
        background("Searching $index…", { it.search(index, body) }) {
            result.text = pretty(it)
            status.text = "Search on $index done"
        }
    }

    private fun <T> background(
        message: String,
        work: (SearchClient) -> T,
        done: (T) -> Unit,
    ) {
        val connection = connections.selectedItem as? Connection ?: return
        status.text = message
        val mine = ++generation
        ApplicationManager.getApplication().executeOnPooledThread {
            val outcome =
                try {
                    Result.success(SearchClient(connection, source.secret(connection)).use(work))
                } catch (e: SearchException) {
                    Result.failure(e)
                }
            ApplicationManager.getApplication().invokeLater({
                if (mine != generation) return@invokeLater
                outcome.fold(done) { status.text = StringUtil.shortenTextWithEllipsis(it.message.orEmpty(), STATUS_CHARS, 0) }
            }, ModalityState.stateForComponent(this))
        }
    }

    private fun selectedIndex(): String? = table.selectedRow.takeIf { it >= 0 }?.let { indices.rows[table.convertRowIndexToModel(it)].name }

    private fun openSettings() {
        ShowSettingsUtil.getInstance().showSettingsDialog(project, ShardviewConfigurable::class.java)
        reloadConnections()
    }

    private fun jsonEditor(viewer: Boolean): EditorTextField {
        val document = EditorFactory.getInstance().createDocument("")
        return object : EditorTextField(document, project, FileTypeManager.getInstance().getFileTypeByExtension("json"), viewer, false) {
            override fun createEditor() =
                super.createEditor().apply {
                    setVerticalScrollbarVisible(true)
                    setHorizontalScrollbarVisible(true)
                    settings.isLineNumbersShown = true
                }
        }.also { it.setDisposedWith(parent) }
    }

    private class IndexTableModel : AbstractTableModel() {
        var rows: List<IndexInfo> = emptyList()
            private set

        fun set(list: List<IndexInfo>) {
            rows = list
            fireTableDataChanged()
        }

        override fun getRowCount() = rows.size

        override fun getColumnCount() = COLUMNS.size

        override fun getColumnName(column: Int) = COLUMNS[column]

        override fun getValueAt(
            row: Int,
            column: Int,
        ): Any {
            val index = rows[row]
            return when (column) {
                0 -> index.name
                1 -> index.health
                DOCS_COLUMN -> index.luceneDocs
                else -> StringUtil.formatFileSize(index.sizeBytes)
            }
        }
    }

    private companion object {
        val COLUMNS = listOf("Index", "Health", "Docs (Lucene)", "Size")
        const val DOCS_COLUMN = 2
        const val DOCS_TIP =
            "Lucene documents, as the engine reports them: hidden nested documents are included. " +
                "Use the count tool or a count query for the number of top-level documents."
        const val DEFAULT_QUERY = """{
  "query": {
    "match_all": {}
  },
  "size": 10
}"""
        const val INDICES_SPLIT = 0.6f
        const val MIN_TABS_HEIGHT = 60
        const val CONSOLE_SPLIT = 0.4f
        const val STATUS_CHARS = 200
        val PRETTY = Json { prettyPrint = true }

        fun pretty(json: JsonElement): String = PRETTY.encodeToString(JsonElement.serializer(), json)

        fun button(
            text: String,
            icon: javax.swing.Icon,
            action: () -> Unit,
        ) = JButton(text, icon).apply { addActionListener { action() } }
    }
}
