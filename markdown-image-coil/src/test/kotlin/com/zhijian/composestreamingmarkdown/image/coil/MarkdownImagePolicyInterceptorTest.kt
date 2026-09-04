package com.zhijian.composestreamingmarkdown.image.coil

import com.zhijian.composestreamingmarkdown.compose.MarkdownImagePolicy
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MarkdownImagePolicyInterceptorTest {
    private val policy = MarkdownImagePolicy.HttpsAllowlist(setOf("images.example.com"))

    @Test
    fun `allowed request proceeds`() {
        val chain = FakeChain("https://images.example.com/image.png")

        val response = MarkdownImagePolicyInterceptor(policy).intercept(chain)

        assertEquals(200, response.code)
        assertEquals(1, chain.proceedCount)
    }

    @Test
    fun `redirect request to a different host is rejected before network proceeds`() {
        val redirectedChain = FakeChain("https://tracking.example.net/image.png")

        assertThrows(IOException::class.java) {
            MarkdownImagePolicyInterceptor(policy).intercept(redirectedChain)
        }
        assertEquals(0, redirectedChain.proceedCount)
    }

    @Test
    fun `http and https policy revalidates redirected remote requests`() {
        val remotePolicy = MarkdownImagePolicy.HttpAndHttps
        val httpChain = FakeChain("http://images.example.com/image.png")
        val httpsRedirectChain = FakeChain("https://cdn.example.net/image.png")

        assertEquals(200, MarkdownImagePolicyInterceptor(remotePolicy).intercept(httpChain).code)
        assertEquals(
            200,
            MarkdownImagePolicyInterceptor(remotePolicy).intercept(httpsRedirectChain).code,
        )
        assertEquals(1, httpChain.proceedCount)
        assertEquals(1, httpsRedirectChain.proceedCount)
    }
}

private class FakeChain(destination: String) : Interceptor.Chain {
    private val request = Request.Builder().url(destination).build()
    var proceedCount: Int = 0
        private set

    override fun request(): Request = request

    override fun proceed(request: Request): Response {
        proceedCount += 1
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .build()
    }

    override fun connection(): Connection? = null

    override fun call(): Call = error("Not used")

    override fun connectTimeoutMillis(): Int = 0

    override fun withConnectTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this

    override fun readTimeoutMillis(): Int = 0

    override fun withReadTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this

    override fun writeTimeoutMillis(): Int = 0

    override fun withWriteTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
}
