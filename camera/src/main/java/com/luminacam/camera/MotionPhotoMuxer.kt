package com.luminacam.camera

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets

object MotionPhotoMuxer {

    private const val XMP_HEADER = "http://ns.adobe.com/xap/1.0/\u0000"

    fun buildMotionPhotoBytes(
        processedJpegBytes: ByteArray,
        mp4VideoFile: File,
        presentationTimestampUs: Long = 1_500_000L
    ): ByteArray {
        val videoBytes = mp4VideoFile.readBytes()
        val xmpPacket = buildXmpManifest(
            videoLengthBytes = videoBytes.size,
            presentationTimestampUs = presentationTimestampUs
        ).toByteArray(StandardCharsets.UTF_8)

        val app1PayloadSize = 2 + XMP_HEADER.length + xmpPacket.size
        require(app1PayloadSize <= 65535) { "Paket XMP melebihi batas segmen JPEG APP1." }

        val out = ByteArrayOutputStream(processedJpegBytes.size + videoBytes.size + app1PayloadSize + 16)

        require(
            processedJpegBytes.size >= 4 &&
                processedJpegBytes[0] == 0xFF.toByte() &&
                processedJpegBytes[1] == 0xD8.toByte()
        ) { "Stream JPEG tidak valid." }

        out.write(processedJpegBytes, 0, 2)

        out.write(0xFF)
        out.write(0xE1)
        out.write((app1PayloadSize shr 8) and 0xFF)
        out.write(app1PayloadSize and 0xFF)
        out.write(XMP_HEADER.toByteArray(StandardCharsets.US_ASCII))
        out.write(xmpPacket)

        out.write(processedJpegBytes, 2, processedJpegBytes.size - 2)
        out.write(videoBytes)

        return out.toByteArray()
    }

    private fun buildXmpManifest(videoLengthBytes: Int, presentationTimestampUs: Long): String {
        return """
            <?xpacket begin="﻿" id="W5M0MpCehiHzreSzNTczkc9d"?>
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description rdf:about=""
                  xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
                  xmlns:Container="http://ns.google.com/photos/1.0/container/"
                  xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
                  GCamera:MotionPhoto="1"
                  GCamera:MotionPhotoVersion="1"
                  GCamera:MotionPhotoPresentationTimestampUs="$presentationTimestampUs">
                  <Container:Directory>
                    <rdf:Seq>
                      <rdf:li rdf:parseType="Resource">
                        <Container:Item
                          Item:Mime="image/jpeg"
                          Item:Semantic="Primary"
                          Item:Length="0"
                          Item:Padding="0"/>
                      </rdf:li>
                      <rdf:li rdf:parseType="Resource">
                        <Container:Item
                          Item:Mime="video/mp4"
                          Item:Semantic="MotionPhoto"
                          Item:Length="$videoLengthBytes"
                          Item:Padding="0"/>
                      </rdf:li>
                    </rdf:Seq>
                  </Container:Directory>
                </rdf:Description>
              </rdf:RDF>
            </x:xmpmeta>
            <?xpacket end="w"?>
        """.trimIndent()
    }

    fun extractEmbeddedVideoOffset(file: File): Pair<Long, Long>? {
        val totalSize = file.length()
        if (totalSize < 512) return null
        val headerBytes = ByteArray(minOf(totalSize, 65536L).toInt())
        file.inputStream().use { it.read(headerBytes) }
        val text = String(headerBytes, StandardCharsets.UTF_8)
        val regex = Regex("""Item:Length="(\d+)"""")
        val matches = regex.findAll(text).mapNotNull { it.groupValues[1].toLongOrNull() }.toList()
        val videoLength = matches.lastOrNull { it > 0L && it < totalSize } ?: return null
        val offset = totalSize - videoLength
        return offset to videoLength
    }
}
