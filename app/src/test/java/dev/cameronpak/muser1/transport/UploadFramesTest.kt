package dev.cameronpak.muser1.transport

import org.junit.Assert.*
import org.junit.Test

class UploadFramesTest {
    @Test fun uploadKeepsStreamOpenUntilBodyAndIncludesMultipartBoundary() {
        val body = uploadBody("state/test", "contents".toByteArray())
        val frames = uploadFrames(7, "/fs/upload", body)
        val request = frames[0].value as ApplicationRequest
        val chunk = frames[1].value as BodyChunk
        assertEquals(listOf(7L, 7L), frames.map { it.streamId })
        assertFalse(request.end)
        assertTrue(request.headers.any { it.key == "content-type" && it.value == body.contentType().toString() && it.value.contains("boundary=") })
        assertTrue(chunk.end)
        assertTrue(chunk.data.toString(Charsets.UTF_8).contains("state/test"))
        assertTrue(chunk.data.toString(Charsets.UTF_8).contains("name=\"overwrite\""))
        assertTrue(chunk.data.toString(Charsets.UTF_8).contains("\r\n\r\ntrue\r\n"))
        assertTrue(chunk.data.toString(Charsets.UTF_8).contains("contents"))
    }
}
