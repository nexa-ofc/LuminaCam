package com.luminacam.processing

import java.util.concurrent.ConcurrentHashMap

object FrameBufferPool {
    private val bytePools = ConcurrentHashMap<Int, ArrayDeque<ByteArray>>()
    private val intPools = ConcurrentHashMap<Int, ArrayDeque<IntArray>>()

    fun obtainByteArray(size: Int): ByteArray {
        val queue = bytePools[size] ?: return ByteArray(size)
        synchronized(queue) {
            return queue.removeFirstOrNull() ?: ByteArray(size)
        }
    }

    fun recycleByteArray(array: ByteArray) {
        val queue = bytePools.getOrPut(array.size) { ArrayDeque(4) }
        synchronized(queue) {
            if (queue.size < 4) queue.addLast(array)
        }
    }

    fun obtainIntArray(size: Int): IntArray {
        val queue = intPools[size] ?: return IntArray(size)
        synchronized(queue) {
            return queue.removeFirstOrNull() ?: IntArray(size)
        }
    }

    fun recycleIntArray(array: IntArray) {
        val queue = intPools.getOrPut(array.size) { ArrayDeque(4) }
        synchronized(queue) {
            if (queue.size < 4) queue.addLast(array)
        }
    }
}
