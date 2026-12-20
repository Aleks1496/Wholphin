package com.github.damontecres.wholphin.api.homemedia

import java.net.Socket
import java.net.URI
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class ExternalStreamTest {
    @Test fun resultIsBoundedAndMissingDataDoesNotResetHistory() {
        assertEquals(32000L to 60000L, ExternalResult(0,32000,60000).progress(0))
        assertEquals(60000L to 60000L, ExternalResult(1,null,null).progress(60000))
        assertNull(ExternalResult(0,null,null).progress(60000))
        assertNull(ExternalResult(0,80000,60000).progress(0))
        assertNull(ExternalResult(0,0,60000).progress(0))
        assertTrue(runCatching { ExternalResult(4,null,null).progress(0) }.exceptionOrNull() is IOException)
    }

    @Test fun relayAllowsOnlyItsOwnPathAndForwardsByteRanges() {
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            calls.incrementAndGet()
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(206).message("Partial Content")
                .header("Content-Range", "bytes 5-7/20").header("Content-Length", "3")
                .header("Set-Cookie","private").body("abc".toResponseBody()).build()
        }.build()
        val relay = LocalVideoRelay { method, range ->
            require(range == "bytes=5-7")
            client.newCall(Request.Builder().url("https://example.invalid/").method(method,null).build())
        }
        val url = URI(relay.url)
        fun send(path: String, method: String = "GET"): String =
            Socket(url.host,url.port).use { s ->
                s.soTimeout = 4000
                s.getOutputStream().write(("$method $path HTTP/1.1\r\nHost: ${url.authority}\r\n" +
                    "Range: bytes=5-7\r\nAuthorization: private\r\n\r\n").toByteArray())
                s.getInputStream().bufferedReader().readText()
            }
        relay.use {
            assertEquals("127.0.0.1",url.host)
            assertTrue(send("/wrong").startsWith("HTTP/1.1 404"))
            assertTrue(send(url.path,"POST").startsWith("HTTP/1.1 404"))
            assertEquals(0,calls.get())
            val result = send(url.path)
            assertTrue(result.contains("Content-Range: bytes 5-7/20"))
            assertTrue(result.endsWith("abc"))
            assertFalse(result.contains("private"))
            assertTrue(send(url.path,"HEAD").endsWith("\r\n\r\n"))
            assertEquals(2,calls.get())
        }
        assertTrue(runCatching { send(url.path) }.isFailure)
    }
}
