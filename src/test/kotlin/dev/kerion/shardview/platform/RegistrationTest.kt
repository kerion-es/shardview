package dev.kerion.shardview.platform

import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.mcpserver.McpToolset
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurableEP
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.wm.ToolWindowEP
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.xmlb.XmlSerializer
import dev.kerion.shardview.connection.AuthType
import dev.kerion.shardview.connection.Connection
import dev.kerion.shardview.connection.ConnectionStore
import dev.kerion.shardview.mcp.ShardviewToolset
import dev.kerion.shardview.ui.ShardviewPanel

class RegistrationTest : BasePlatformTestCase() {
    fun testToolsetIsRegisteredWithTheMcpServer() {
        assertTrue(McpToolset.EP.extensionList.any { it is ShardviewToolset })
    }

    fun testToolWindowIsRegisteredAndItsPanelBuilds() {
        val ep = ToolWindowEP.EP_NAME.extensionList.single { it.id == "Shardview" }
        assertEquals("dev.kerion.shardview.ui.ShardviewToolWindowFactory", ep.factoryClass)
        val disposable = Disposer.newDisposable()
        try {
            val panel = ShardviewPanel(project, ConnectionStore.getInstance(), disposable)
            assertTrue(panel.componentCount > 0)
        } finally {
            Disposer.dispose(disposable)
        }
    }

    fun testSettingsPageIsRegistered() {
        val eps = ExtensionPointName<ConfigurableEP<Configurable>>("com.intellij.applicationConfigurable").extensionList
        assertTrue(eps.any { it.id == "dev.kerion.shardview" })
    }

    fun testSecretsGoToThePasswordSafeAndNeverToTheSettingsFile() {
        val store = ConnectionStore.getInstance()
        val connection = Connection("prod", "https://search.example:9200", AuthType.BASIC, "reader")
        try {
            store.replaceAll(listOf(connection), mapOf("prod" to "s3cret-value"))
            val xml = JDOMUtil.write(XmlSerializer.serialize(store.state))
            assertFalse(xml.contains("s3cret-value"))
            assertTrue(xml.contains("reader"))
            assertEquals("s3cret-value", store.secret(store.find("prod")!!))
            assertEquals("s3cret-value", PasswordSafe.instance.getPassword(CredentialAttributes(generateServiceName("Shardview", "prod"))))

            store.replaceAll(emptyList(), emptyMap())
            assertNull(PasswordSafe.instance.getPassword(CredentialAttributes(generateServiceName("Shardview", "prod"))))
        } finally {
            store.replaceAll(emptyList(), emptyMap())
        }
    }
}
