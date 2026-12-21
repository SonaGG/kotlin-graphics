/*
 * Copyright 2026 Sona Interactive, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package gg.sona.graphics.dxgi

import gg.sona.graphics.runtime.Memory
import gg.sona.graphics.runtime.MemoryStack

/** Thrown when a COM method or a Direct3D function gives a failure [result]. */
class ComException(val result: Int, val operation: String) : RuntimeException("$operation failed: 0x${result.toUInt().toString(16).uppercase()}")

/** Returns [result]. Throws a [ComException] when [result] is a failure code. */
fun checkHResult(result: Int, operation: String): Int {
    if (result < 0) throw ComException(result, operation)
    return result
}

/** Returns a [Guid] in permanent native memory from the registry form of [text]. */
fun guid(text: String): Guid {
    val hex = text.replace("-", "")
    val guid = Guid(Memory.allocate(Guid.SIZE))
    Memory.putInt(guid.address, hex.substring(0, 8).toLong(16).toInt())
    Memory.putShort(guid.address + 4, hex.substring(8, 12).toInt(16).toShort())
    Memory.putShort(guid.address + 6, hex.substring(12, 16).toInt(16).toShort())
    for (i in 0 until 8) Memory.putByte(guid.address + 8 + i, hex.substring(16 + i * 2, 18 + i * 2).toInt(16).toByte())
    return guid
}

/** Allocates [text] as a null-terminated UTF-16 string on this stack. */
fun MemoryStack.utf16(text: String): Long {
    val address = allocate(text.length * 2L + 2, 2)
    for (i in text.indices) Memory.putShort(address + i * 2L, text[i].code.toShort())
    Memory.putShort(address + text.length * 2L, 0)
    return address
}

/** Reads a null-terminated UTF-16 string of at most [maxLength] characters at [address]. */
fun Memory.readUtf16(address: Long, maxLength: Int = Int.MAX_VALUE): String = buildString {
    for (i in 0 until maxLength) {
        val char = getShort(address + i * 2L).toInt().toChar()
        if (char == '\u0000') break
        append(char)
    }
}
