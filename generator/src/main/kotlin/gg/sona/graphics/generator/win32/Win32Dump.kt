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
package gg.sona.graphics.generator.win32

import java.io.File

class Win32Type(val base: String, val pointers: Int, val count: Int) {
    companion object {
        fun parse(text: String): Win32Type {
            val count = Regex("""\[(\d+)]$""").find(text)?.groupValues?.get(1)?.toInt() ?: 0
            val plain = text.substringBefore('[')
            return Win32Type(plain.trimEnd('*'), plain.length - plain.trimEnd('*').length, count)
        }
    }
}

class Win32Param(val name: String, val type: Win32Type, val out: Boolean, val optional: Boolean)

class Win32Method(val name: String, val params: List<Win32Param>, val returns: Win32Type, val raw: Boolean)

class Win32Interface(val name: String, val base: String?, val guid: String) {
    val methods = ArrayList<Win32Method>()
}

class Win32Field(val name: String, val type: Win32Type)

class Win32Struct(val name: String, val union: Boolean) {
    val fields = ArrayList<Win32Field>()
}

class Win32Enum(val name: String, val flags: Boolean) {
    val values = ArrayList<Pair<String, Int>>()
}

class Win32Function(val library: String, val method: Win32Method)

class Win32Dump(val module: String, file: File) {
    val interfaces = LinkedHashMap<String, Win32Interface>()
    val structs = LinkedHashMap<String, Win32Struct>()
    val enums = LinkedHashMap<String, Win32Enum>()
    val functions = ArrayList<Win32Function>()
    val constants = LinkedHashMap<String, Int>()

    init {
        var members: ((String) -> Unit)? = null
        for (line in file.readLines()) {
            if (line.isBlank()) continue
            if (line.startsWith("  ")) {
                members!!(line.trim())
                continue
            }
            val words = line.split(' ')
            members = when (words[0]) {
                "interface" -> {
                    val type = if (words[2] == ":") Win32Interface(words[1], words[3], words[4]) else Win32Interface(words[1], null, words[2])
                    interfaces[type.name] = type
                    ({ type.methods += method(it) })
                }
                "struct", "union" -> {
                    val type = Win32Struct(words[1], words[0] == "union")
                    structs[type.name] = type
                    ({ type.fields += Win32Field(it.substringBefore(": "), Win32Type.parse(it.substringAfter(": "))) })
                }
                "enum", "flags" -> {
                    val type = Win32Enum(words[1], words[0] == "flags")
                    enums[type.name] = type
                    ({ type.values += it.substringBefore(" = ") to it.substringAfter(" = ").toInt() })
                }
                "function" -> {
                    functions += Win32Function(words[1], method(line.substringAfter("${words[1]} ")))
                    null
                }
                "const" -> {
                    constants[words[1].removeSuffix(":")] = line.substringAfter(" = ").toInt()
                    null
                }
                else -> error("Unknown declaration $line")
            }
        }
    }

    private fun method(text: String): Win32Method {
        val returns = text.substringAfterLast("): ")
        val params = text.substringAfter('(').substringBeforeLast("): ").split(", ").filter { it.isNotEmpty() }.map { param ->
            val words = param.substringBefore(": ").split(' ')
            Win32Param(words.last(), Win32Type.parse(param.substringAfter(": ")), "out" in words, "opt" in words)
        }
        return Win32Method(text.substringBefore('('), params, Win32Type.parse(returns.removeSuffix("!")), returns.endsWith("!"))
    }
}
