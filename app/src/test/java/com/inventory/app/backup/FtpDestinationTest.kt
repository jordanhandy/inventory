package com.inventory.app.backup

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.apache.ftpserver.DataConnectionConfigurationFactory
import org.apache.ftpserver.FtpServer
import org.apache.ftpserver.FtpServerFactory
import org.apache.ftpserver.listener.ListenerFactory
import org.apache.ftpserver.ssl.SslConfigurationFactory
import org.apache.ftpserver.usermanager.impl.BaseUser
import org.apache.ftpserver.usermanager.impl.WritePermission
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.security.KeyStore
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread

class FtpDestinationTest {
    @get:Rule val home = TemporaryFolder()
    private var server: FtpServer? = null

    companion object {
        private lateinit var keys: File

        /** One key for this computer, one for another host. */
        @BeforeClass @JvmStatic fun makeKeys() {
            keys = Files.createTempDirectory("ftp-keys").toFile()
            for ((name, host) in listOf("good" to "ip:127.0.0.1", "other" to "dns:elsewhere.example")) {
                val command = listOf(
                    System.getProperty("java.home") + "/bin/keytool", "-genkeypair", "-alias", "k", "-keyalg", "RSA", "-keysize", "2048",
                    "-dname", "CN=test", "-ext", "san=$host", "-storetype", "PKCS12", "-storepass", "secret", "-keystore", File(keys, name).path,
                )
                assertEquals(0, ProcessBuilder(command).redirectErrorStream(true).start().also { it.inputStream.readBytes() }.waitFor())
            }
        }

        @AfterClass @JvmStatic fun deleteKeys() { keys.deleteRecursively() }

        fun trusting(name: String): SSLContext {
            val store = KeyStore.getInstance("PKCS12").apply { File(keys, name).inputStream().use { load(it, "secret".toCharArray()) } }
            val trusted = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null); setCertificateEntry("k", store.getCertificate("k")) }
            val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trusted) }
            return SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
        }
    }

    private fun start(key: String? = null, implicit: Boolean = false, writable: Boolean = true): Int {
        val listener = ListenerFactory().apply {
            port = 0
            serverAddress = "127.0.0.1"
            if (key != null) {
                sslConfiguration = SslConfigurationFactory().apply { keystoreFile = File(keys, key); keystorePassword = "secret" }.createSslConfiguration()
                isImplicitSsl = implicit
            }
            dataConnectionConfiguration = DataConnectionConfigurationFactory().createDataConnectionConfiguration()
        }.createListener()
        val factory = FtpServerFactory().apply { listeners = mutableMapOf("default" to listener) }
        factory.userManager.save(BaseUser().apply {
            name = "me"; password = "päss"; homeDirectory = home.root.path
            authorities = if (writable) listOf(WritePermission()) else emptyList()
        })
        File(home.root, "my backups").mkdirs()
        server = factory.createServer().also { it.start() }
        return listener.port
    }

    @After fun tearDown() { server?.stop() }

    private fun open(port: Int, scheme: String = "ftp", path: String = "my%20backups", password: String = "päss", tls: SSLContext = trusting("good")) =
        FtpDestination(parseServerAddress("$scheme://127.0.0.1:$port/$path"), "me", password, tls)

    private fun failure(folder: BackupDestination, block: suspend (BackupDestination) -> Unit = { it.list() }) =
        assertThrows(BackupServerException::class.java) { runBlocking { block(folder) } }

    private fun roundTrip(folder: BackupDestination) = runBlocking {
        assertTrue(folder.list().isEmpty())
        val bytes = ByteArray(300_000) { it.toByte() }
        val file = folder.create("a b+ü.partial")
        folder.write(file) { it.write(bytes) }
        assertEquals(listOf("a b+ü.partial"), folder.list().map { it.name })
        assertArrayEquals(bytes, folder.input(folder.list().single()).use { it.readBytes() })
        val renamed = folder.rename(file, "a b.zip")!!
        assertEquals(listOf("a b.zip"), folder.list().map { it.name })
        assertTrue(File(home.root, "my backups/a b.zip").isFile)
        folder.delete(renamed)
        folder.delete(renamed)
        folder.check()
        assertTrue(folder.list().isEmpty())
    }

    @Test fun `files can be written, listed, read, renamed and deleted`() = roundTrip(open(start()))

    @Test fun `the same works encrypted`() = roundTrip(open(start("good"), "ftps"))

    @Test fun `an untrusted certificate and one for another host are refused`() {
        val good = start("good")
        assertEquals("The certificate of the server is not trusted", failure(open(good, "ftps", tls = trusting("other"))).message)
        server!!.stop()
        assertEquals("The certificate of the server is not trusted", failure(open(start("other"), "ftps", tls = trusting("other"))).message)
    }

    @Test fun `a server without encryption is refused before the password is sent`() {
        val e = failure(open(start(), "ftps", password = "wrong"))
        assertEquals("The server does not offer an encrypted connection (FTPS)", e.message)
        assertFalse(shouldRetry(e, 0))
    }

    @Test fun `each problem has its own message`() {
        val port = start(writable = false)
        assertEquals("The server refused the user name or password", failure(open(port, password = "wrong")).message)
        assertEquals("The folder does not exist on the server", failure(open(port, path = "gone")).message)
        assertEquals("The server does not allow this in that folder", failure(open(port)) { it.check() }.message)
        val offline = failure(open(1))
        assertEquals("The connection to the server failed", offline.message)
        assertTrue(shouldRetry(offline, 0))
        val public = failure(FtpDestination(parseServerAddress("ftp://93.184.215.14/x"), "me", "pw"))
        assertTrue(public.message, public.message!!.contains("private network"))
    }

    /** Answers like a server that loses the data connection after three bytes. */
    private fun cutting(block: (Int) -> Unit) {
        val local = InetAddress.getLoopbackAddress()
        ServerSocket(0, 5, local).use { control ->
            thread {
                // A client that leaves early must not end the server.
                while (!control.isClosed) runCatching {
                    control.accept().use { socket ->
                        val out = socket.getOutputStream()
                        fun say(text: String) { out.write("$text\r\n".toByteArray()); out.flush() }
                        var data: ServerSocket? = null
                        say("220 hi")
                        for (line in socket.getInputStream().bufferedReader().lineSequence()) when (line.substringBefore(' ')) {
                            "USER" -> say("331 ok")
                            "PASS" -> say("230 ok")
                            "EPSV" -> { data = ServerSocket(0, 5, local); say("229 ok (|||${data.localPort}|)") }
                            "RETR" -> { say("150 ok"); data!!.accept().use { it.getOutputStream().write("abc".toByteArray()) }; say("426 cut") }
                            "STOR" -> { say("150 ok"); data!!.accept().use { it.getInputStream().read(ByteArray(3)) }; say("426 cut") }
                            else -> say("200 ok")
                        }
                    }
                }
            }
            block(control.localPort)
        }
    }

    @Test fun `a connection cut during reading or writing is a connection problem, not a damaged backup`() = cutting { port ->
        val big: suspend (java.io.OutputStream) -> Unit = { out -> repeat(200) { out.write(ByteArray(65536)) } }
        val problems = listOf(
            failure(open(port, path = "")) { it.input(BackupFile("a", "a")).use { s -> s.readBytes() } },
            failure(open(port, path = "")) { it.write(BackupFile("a", "a"), big) },
            failure(open(port, path = "")) { it.write(BackupFile("a", "a")) { out -> out.write(1) } },
        )
        assertTrue(problems.all { shouldRetry(it, 0) })
        assertFalse(problems.toString(), problems.any { it.message!!.contains("in time") })
    }

    @Test fun `a backup that fails or stops halfway ends at once`() {
        val folder = open(start("good"), "ftps")
        assertThrows(IllegalStateException::class.java) { runBlocking { folder.write(BackupFile("a", "a")) { it.write(1); error("stop") } } }
        runBlocking {
            val started = CompletableDeferred<Unit>()
            val upload = launch(Dispatchers.IO) { folder.write(BackupFile("b", "b")) { it.write(1); started.complete(Unit); awaitCancellation() } }
            started.await()
            withTimeout(3000) { upload.cancelAndJoin() }
        }
    }
}
