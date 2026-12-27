package com.wa2c.android.cifsdocumentsprovider.data.storage.apache

import com.wa2c.android.cifsdocumentsprovider.data.storage.apache.utils.FtpDirectAccess
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.FolderEntry
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.LinkTarget
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.TreeMap
import kotlin.concurrent.thread

class FtpDirectAccessTest {

    /** Path and content (null: folder, "-> path": link) */
    private val files = TreeMap<String, String?>(
        mapOf(
            "/work" to null, "/work/a b.txt" to "abc", "/work/sub" to null, "/work/sub/c.txt" to "c",
            "/work/folderLink" to "-> /other", "/work/fileLink" to "-> /other/d.txt", "/work/broken" to "-> /none",
            "/other" to null, "/other/d.txt" to "ddd",
        )
    )
    private val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    private lateinit var access: FtpDirectAccess

    private fun isLink(path: String) = files[path]?.startsWith("-> ") == true

    private fun real(path: String): String {
        var current = ""
        path.split('/').filter { it.isNotEmpty() }.forEach {
            current += "/$it"
            if (isLink(current)) current = files.getValue(current)!!.removePrefix("-> ")
        }
        return current.ifEmpty { "/" }
    }

    private fun isFolder(path: String) = path == "/" || (files.containsKey(path) && files[path] == null)

    private fun serve() = server.accept().use { socket ->
        val reader = socket.getInputStream().bufferedReader()
        val passive = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        var current = "/"
        fun reply(text: String) = socket.getOutputStream().write("$text\r\n".toByteArray())
        fun reply(isSuccess: Boolean) = reply(if (isSuccess) "250 OK" else "550 Failed")
        reply("220 Ready")
        while (true) {
            val line = reader.readLine() ?: break
            val path = line.substringAfter(' ', "")
            when (line.substringBefore(' ')) {
                "USER", "TYPE" -> reply("230 OK")
                "SYST" -> reply("215 UNIX Type: L8")
                "PASV" -> passive.localPort.let { reply("227 OK (127,0,0,1,${it / 256},${it % 256})") }
                "PWD" -> reply("257 \"$current\"")
                "CWD" -> isFolder(real(path)).let { if (it) current = real(path); reply(it) }
                "SIZE" -> files[real(path)].let { reply(if (it == null) "550 Failed" else "213 ${it.length}") }
                "DELE" -> reply((files[path] != null).also { if (it) files.remove(path) })
                "RMD" -> reply((isFolder(path) && files.keys.none { it.startsWith("$path/") }).also { if (it) files.remove(path) })
                "MKD" -> reply(!files.containsKey(path).also { if (!it) files[path] = null })
                "LIST" -> {
                    reply("150 OK")
                    passive.accept().use { data ->
                        files.filterKeys { it.substringBeforeLast('/') == current.trimEnd('/') }.forEach { (key, value) ->
                            val type = if (isLink(key)) 'l' else if (value == null) 'd' else '-'
                            val link = if (isLink(key)) " $value" else ""
                            data.getOutputStream().write("${type}rwxr-xr-x 1 u g 3 Jan 01 2020 ${key.substringAfterLast('/')}$link\r\n".toByteArray())
                        }
                    }
                    reply("226 OK")
                }
                "RETR" -> {
                    val content = files[real(path)]
                    if (content == null) reply(false) else {
                        reply("150 OK")
                        passive.accept().use { it.getOutputStream().write(content.toByteArray()) }
                        reply("226 OK")
                    }
                }
                "STOR" -> {
                    reply("150 OK")
                    files[path] = passive.accept().use { it.getInputStream().readBytes().decodeToString() }
                    reply("226 OK")
                }
                else -> reply("502 Not implemented")
            }
        }
        passive.close()
    }

    @Before
    fun setUp() {
        thread(isDaemon = true) { serve() }
        val client = FTPClient().apply {
            setDefaultTimeout(5000)
            connect(server.inetAddress, server.localPort)
            login("user", "")
            setFileType(FTP.BINARY_FILE_TYPE)
            enterLocalPassiveMode()
        }
        access = FtpDirectAccess(client)
    }

    @After
    fun tearDown() {
        access.close()
        server.close()
    }

    @Test
    fun entries_distinguishLinks() {
        assertEquals(
            setOf(
                FolderEntry("a b.txt", isFolder = false), FolderEntry("sub", isFolder = true),
                FolderEntry("folderLink", isFolder = false, isLink = true),
                FolderEntry("fileLink", isFolder = false, isLink = true),
                FolderEntry("broken", isFolder = false, isLink = true),
            ),
            access.getEntries("/work").toSet()
        )
    }

    @Test
    fun resolveLink() {
        assertEquals(LinkTarget("/work/folderLink", isFolder = true), access.resolveLink("/work/folderLink"))
        assertEquals(LinkTarget("/work/fileLink", isFolder = false), access.resolveLink("/work/fileLink"))
        assertNull(access.resolveLink("/work/broken"))
        assertEquals("/other", access.getRealPath("/work/folderLink"))
    }

    @Test
    fun copyStreams() {
        access.createFolder("/new")
        val content = access.openInput("/work/fileLink").use { it.readBytes() }
        access.openOutput("/new/x.txt").use { it.write(content) }
        // The connection is still available.
        assertEquals(listOf(FolderEntry("x.txt", isFolder = false)), access.getEntries("/new"))
        assertEquals("ddd", files["/new/x.txt"])
        assertThrows(IOException::class.java) { access.openInput("/none") }
    }

    @Test
    fun delete_linkIsNotFollowed() {
        access.delete("/work")
        assertEquals(setOf("/other", "/other/d.txt"), files.keys.toSet())
    }

    @Test
    fun deleteFolderLink_keepsTarget() {
        access.delete("/work/folderLink")
        assertEquals(false, files.containsKey("/work/folderLink"))
        assertEquals("ddd", files["/other/d.txt"])
    }
}
