package com.jixiexiaoge.drivingassist.tripcenter

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertTrue
import org.junit.Test

class TripDownloadTest {
    @Test
    fun cancellingDownloadInterruptsBlockedHttpCall() = runBlocking {
        // Given
        val started = CompletableDeferred<Unit>()
        val cancelled = CountDownLatch(1)
        val client = OkHttpClient.Builder()
            .eventListener(object : EventListener() {
                override fun canceled(call: Call) = cancelled.countDown()
            })
            .addInterceptor {
                started.complete(Unit)
                cancelled.await(5, TimeUnit.SECONDS)
                throw IOException("Stopped")
            }.build()
        val call = client.newCall(Request.Builder().url("http://localhost/segment").build())

        // When
        val job = launch { call.useCancellable { error("Unexpected response") } }
        withTimeout(3_000) {
            started.await()
            job.cancelAndJoin()
        }

        // Then
        assertTrue(call.isCanceled())
        assertTrue(job.isCancelled)
    }
}
