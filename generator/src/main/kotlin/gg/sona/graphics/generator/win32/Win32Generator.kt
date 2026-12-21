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

import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.BOOLEAN
import com.squareup.kotlinpoet.BYTE
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.DOUBLE
import com.squareup.kotlinpoet.FLOAT
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.INT
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.LONG
import com.squareup.kotlinpoet.LambdaTypeName
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.SHORT
import com.squareup.kotlinpoet.STRING
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.UNIT
import com.squareup.kotlinpoet.joinToCode
import gg.sona.graphics.generator.LICENSE_HEADER
import gg.sona.graphics.generator.writeInvokers
import java.io.File

private const val RUNTIME = "gg.sona.graphics.runtime"
private const val DXGI = "gg.sona.graphics.dxgi"
private val MEMORY = ClassName(RUNTIME, "Memory")
private val STACK = ClassName(RUNTIME, "MemoryStack")
private val NATIVE_LIBRARY = ClassName(RUNTIME, "NativeLibrary")
private val STACK_PROPERTY = MemberName(RUNTIME, "stack")
private val MEMORY_STACK = MemberName(RUNTIME, "memoryStack")
private val READ_UTF8 = MemberName(RUNTIME, "readUtf8", isExtension = true)
private val UTF16 = MemberName(DXGI, "utf16", isExtension = true)
private val READ_UTF16 = MemberName(DXGI, "readUtf16", isExtension = true)
private val CHECK = MemberName(DXGI, "checkHResult")
private val GUID_OF = MemberName(DXGI, "guid")
private val GUID = ClassName(DXGI, "Guid")
private val JVM_INLINE = ClassName("kotlin.jvm", "JvmInline")

private class Scalar(val type: TypeName, val size: Long, val access: String, val signature: Char)

private val SCALARS = mapOf(
    "byte" to Scalar(BYTE, 1, "Byte", 'B'),
    "sbyte" to Scalar(BYTE, 1, "Byte", 'B'),
    "short" to Scalar(SHORT, 2, "Short", 'S'),
    "ushort" to Scalar(SHORT, 2, "Short", 'S'),
    "char" to Scalar(SHORT, 2, "Short", 'S'),
    "int" to Scalar(INT, 4, "Int", 'I'),
    "uint" to Scalar(INT, 4, "Int", 'I'),
    "HRESULT" to Scalar(INT, 4, "Int", 'I'),
    "bool" to Scalar(BOOLEAN, 4, "Int", 'I'),
    "float" to Scalar(FLOAT, 4, "Float", 'F'),
    "double" to Scalar(DOUBLE, 8, "Double", 'D'),
    "long" to Scalar(LONG, 8, "Long", 'J'),
    "ulong" to Scalar(LONG, 8, "Long", 'J'),
    "nuint" to Scalar(LONG, 8, "Long", 'J'),
    "handle" to Scalar(LONG, 8, "Long", 'J'),
)
private val POINTER = Scalar(LONG, 8, "Long", 'J')

private fun pascal(name: String) = buildString {
    for (token in name.split('_').filter { it.isNotEmpty() }) {
        if (isNotEmpty() && last().isDigit() && token[0].isDigit()) append('_')
        if (token.any { it.isLowerCase() }) append(token.replaceFirstChar(Char::uppercase))
        else Regex("[A-Z]+|[0-9]+").findAll(token).forEach { run ->
            append(if (run.value.length == 1 || run.value[0].isDigit()) run.value else run.value[0] + run.value.substring(1).lowercase())
        }
    }
}

private fun camel(name: String): String {
    val text = name.replace(Regex("^pp?v?(?=[A-Z])"), "")
    val upper = text.takeWhile { it.isUpperCase() }.length
    return when {
        upper == 0 -> text
        upper == 1 || upper == text.length -> text.substring(0, upper).lowercase() + text.substring(upper)
        text[upper].isLowerCase() -> text.substring(0, upper - 1).lowercase() + text.substring(upper - 1)
        else -> text.substring(0, upper).lowercase() + text.substring(upper)
    }
}

private fun at(offset: Long): CodeBlock = if (offset == 0L) CodeBlock.of("address") else CodeBlock.of("address + %L", offset)

private fun valueClass(name: String, property: String, type: TypeName) = TypeSpec.classBuilder(name)
    .addModifiers(KModifier.VALUE)
    .addAnnotation(JVM_INLINE)
    .primaryConstructor(FunSpec.constructorBuilder().addParameter(property, type).build())
    .addProperty(PropertySpec.builder(property, type).initializer(property).build())

class Win32Generator(private val dumps: List<Win32Dump>, private val output: File) {
    private val own = dumps.first()
    private val pkg = "gg.sona.graphics.${own.module}"
    private val structs = dumps.flatMap { dump -> dump.structs.values.map { it.name to (dump.module to it) } }.toMap()
    private val enums = dumps.flatMap { dump -> dump.enums.values.map { it.name to (dump.module to it) } }.toMap()
    private val interfaces = dumps.flatMap { dump -> dump.interfaces.values.map { it.name to (dump.module to it) } }.toMap()
    private val layouts = HashMap<String, Pair<Long, Long>>()
    private val signatures = LinkedHashMap<String, Pair<List<Char>, Char>>()

    private fun cls(name: String): ClassName = when (name) {
        in structs -> ClassName("gg.sona.graphics.${structs.getValue(name).first}", pascal(name))
        in enums -> ClassName("gg.sona.graphics.${enums.getValue(name).first}", pascal(name))
        in interfaces -> ClassName("gg.sona.graphics.${interfaces.getValue(name).first}", name)
        else -> error("Unknown type $name")
    }

    private fun file(name: String, sourceSet: String = "commonMain", build: FileSpec.Builder.() -> Unit) {
        FileSpec.builder(pkg, name)
            .addAnnotation(
                AnnotationSpec.builder(Suppress::class)
                    .useSiteTarget(AnnotationSpec.UseSiteTarget.FILE)
                    .addMember("%S, %S, %S, %S, %S", "unused", "FunctionName", "PropertyName", "ObjectPropertyName", "LocalVariableName")
                    .build()
            )
            .apply(build)
            .build()
            .let { spec -> File(output, "$sourceSet/kotlin/${pkg.replace('.', '/')}/$name.kt").apply { parentFile.mkdirs() }.writeText(LICENSE_HEADER + spec) }
    }

    private fun scalar(type: Win32Type): Scalar? = when {
        type.pointers > 0 || type.base == "cstr" || type.base == "wstr" -> POINTER
        type.base in enums -> SCALARS.getValue("int")
        else -> SCALARS[type.base]
    }

    private fun element(type: Win32Type): Pair<Long, Long> =
        scalar(type)?.let { it.size to it.size } ?: layout(type.base)

    private fun layout(name: String): Pair<Long, Long> = layouts.getOrPut(name) {
        val struct = structs[name]?.second ?: error("Unknown struct $name")
        var size = 0L
        var align = 1L
        for (field in struct.fields) {
            val (fieldSize, fieldAlign) = element(field.type)
            val total = fieldSize * maxOf(field.type.count, 1)
            size = if (struct.union) maxOf(size, total) else (size + fieldAlign - 1) / fieldAlign * fieldAlign + total
            align = maxOf(align, fieldAlign)
        }
        (size + align - 1) / align * align to align
    }

    private fun offsets(struct: Win32Struct): List<Long> {
        var position = 0L
        return struct.fields.map { field ->
            val (size, align) = element(field.type)
            if (struct.union) 0L else ((position + align - 1) / align * align).also { position = it + size * maxOf(field.type.count, 1) }
        }
    }

    private fun kotlinType(type: Win32Type): TypeName = when {
        type.pointers == 1 && (type.base in structs || type.base in interfaces) -> cls(type.base)
        type.pointers > 0 || type.base == "wstr" -> LONG
        type.base == "cstr" -> STRING
        type.base in enums || type.base in structs -> cls(type.base)
        else -> SCALARS[type.base]?.type ?: error("Unknown type ${type.base}")
    }

    private fun read(type: Win32Type, at: CodeBlock): CodeBlock = when {
        type.pointers == 1 && (type.base in structs || type.base in interfaces) -> CodeBlock.of("%T(%T.getLong(%L))", cls(type.base), MEMORY, at)
        type.pointers > 0 || type.base == "wstr" -> CodeBlock.of("%T.getLong(%L)", MEMORY, at)
        type.base == "cstr" -> CodeBlock.of("%T.getLong(%L).let { if (it == 0L) %S else %T.%M(it) }", MEMORY, at, "", MEMORY, READ_UTF8)
        type.base in enums -> CodeBlock.of("%T(%T.getInt(%L))", cls(type.base), MEMORY, at)
        type.base in structs -> CodeBlock.of("%T(%L)", cls(type.base), at)
        type.base == "bool" -> CodeBlock.of("%T.getInt(%L) != 0", MEMORY, at)
        else -> CodeBlock.of("%T.get%L(%L)", MEMORY, SCALARS.getValue(type.base).access, at)
    }

    private fun write(type: Win32Type, at: CodeBlock): CodeBlock = when {
        type.pointers == 1 && (type.base in structs || type.base in interfaces) -> CodeBlock.of("%T.putLong(%L, value.address)", MEMORY, at)
        type.pointers > 0 || type.base == "wstr" -> CodeBlock.of("%T.putLong(%L, value)", MEMORY, at)
        type.base == "cstr" -> CodeBlock.of("%T.putLong(%L, %M.utf8(value))", MEMORY, at, STACK_PROPERTY)
        type.base in enums -> CodeBlock.of("%T.putInt(%L, value.value)", MEMORY, at)
        type.base in structs -> CodeBlock.of("%T.copy(value.address, %L, %T.SIZE)", MEMORY, at, cls(type.base))
        type.base == "bool" -> CodeBlock.of("%T.putInt(%L, if (value) 1 else 0)", MEMORY, at)
        else -> CodeBlock.of("%T.put%L(%L, value)", MEMORY, SCALARS.getValue(type.base).access, at)
    }

    fun run() {
        output.deleteRecursively()
        writeEnums()
        own.structs.values.chunked(100).forEachIndexed { index, chunk -> file("Structs$index") { chunk.forEach { writeStruct(it) } } }
        own.interfaces.values.chunked(20).forEachIndexed { index, chunk -> file("Interfaces$index") { chunk.forEach { addType(writeInterface(it)) } } }
        writeModule()
        writeInvokers(signatures) { sourceSet, name, build -> file(name, sourceSet, build) }
        println("Generated ${own.structs.size} structs, ${own.interfaces.size} interfaces, ${own.enums.size} enums, ${own.functions.size} functions")
    }

    private fun writeEnums() = file("Enums") {
        for (enum in own.enums.values) {
            val type = cls(enum.name)
            val builder = valueClass(type.simpleName, "value", INT)
            val names = LinkedHashMap<String, Int>()
            for ((name, value) in enum.values) names.putIfAbsent(pascal(name), value)
            val companion = TypeSpec.companionObjectBuilder()
            for ((name, value) in names) companion.addProperty(PropertySpec.builder(name, type).initializer("%T(%L)", type, value).build())
            val toString = FunSpec.builder("toString").addModifiers(KModifier.OVERRIDE).returns(STRING)
            if (enum.flags) {
                if ("None" !in names) companion.addProperty(PropertySpec.builder("None", type).initializer("%T(0)", type).build())
                for ((name, operator, expression) in listOf(
                    Triple("or", false, "value or other.value"),
                    Triple("and", false, "value and other.value"),
                    Triple("plus", true, "value or other.value"),
                    Triple("minus", true, "value and other.value.inv()"),
                )) {
                    builder.addFunction(
                        FunSpec.builder(name).addModifiers(if (operator) KModifier.OPERATOR else KModifier.INFIX)
                            .addParameter("other", type).returns(type).addStatement("return %T($expression)", type).build()
                    )
                }
                builder.addFunction(
                    FunSpec.builder("contains").addModifiers(KModifier.OPERATOR).addParameter("other", type).returns(BOOLEAN)
                        .addStatement("return value and other.value == other.value").build()
                )
                builder.addFunction(FunSpec.builder("isEmpty").returns(BOOLEAN).addStatement("return value == 0").build())
                toString.addStatement("if (value == 0) return %S", "None").addStatement("val parts = ArrayList<String>()")
                for ((name, value) in names) if (value != 0) toString.addStatement("if (%N in this) parts += %S", name, name)
                toString.addStatement("return if (parts.isEmpty()) %P else parts.joinToString(%S)", "${type.simpleName}(\${value})", " | ")
            } else {
                toString.beginControlFlow("return when (value)")
                names.entries.distinctBy { it.value }.forEach { (name, value) -> toString.addStatement("%L -> %S", value, name) }
                toString.addStatement("else -> %P", "${type.simpleName}(\${value})").endControlFlow()
            }
            addType(builder.addFunction(toString.build()).addType(companion.build()).build())
        }
    }

    private fun FileSpec.Builder.writeStruct(struct: Win32Struct) {
        val type = cls(struct.name)
        val (size, align) = layout(struct.name)
        val builder = valueClass(type.simpleName, "address", LONG)
        members(builder, struct, 0L, HashSet())
        builder.addFunction(
            FunSpec.builder("get").addModifiers(KModifier.OPERATOR).addParameter("index", INT).returns(type)
                .addStatement("return %T(address + index.toLong() * SIZE)", type).build()
        )
        builder.addType(
            TypeSpec.companionObjectBuilder()
                .addProperty(PropertySpec.builder("SIZE", LONG, KModifier.CONST).initializer("%L", size).build())
                .addProperty(PropertySpec.builder("ALIGNMENT", LONG, KModifier.CONST).initializer("%L", align).build())
                .addProperty(PropertySpec.builder("NULL", type).initializer("%T(0)", type).build())
                .addFunction(
                    FunSpec.builder("allocate").contextParameter("stack", STACK)
                        .addParameter(ParameterSpec.builder("count", INT).defaultValue("1").build()).returns(type)
                        .addStatement("return %T(stack.allocate(SIZE * count, ALIGNMENT))", type).build()
                )
                .build()
        )
        addType(builder.build())
        addFunction(
            FunSpec.builder(type.simpleName)
                .addModifiers(KModifier.INLINE)
                .contextParameter("stack", STACK)
                .addParameter(ParameterSpec.builder("block", LambdaTypeName.get(type, emptyList(), UNIT)).defaultValue("{}").build())
                .returns(type)
                .addStatement("return %T.allocate().apply(block)", type)
                .build()
        )
    }

    private fun members(builder: TypeSpec.Builder, struct: Win32Struct, base: Long, used: MutableSet<String>) {
        for ((field, offset) in struct.fields.zip(offsets(struct))) {
            val type = field.type
            if (field.name == "Anonymous" && type.pointers == 0 && type.base in structs) {
                members(builder, structs.getValue(type.base).second, base + offset, used)
                continue
            }
            val name = camel(field.name)
            if (!used.add(name)) continue
            val at = at(base + offset)
            when {
                type.count > 0 && type.base == "char" && type.pointers == 0 -> builder.addProperty(
                    PropertySpec.builder(name, STRING).getter(
                        FunSpec.getterBuilder().addStatement("return %T.%M(%L, %L)", MEMORY, READ_UTF16, at, type.count).build()
                    ).build()
                )
                type.count > 0 && type.base in structs && type.pointers == 0 -> builder.addProperty(
                    PropertySpec.builder(name, cls(type.base)).getter(FunSpec.getterBuilder().addStatement("return %T(%L)", cls(type.base), at).build()).build()
                )
                type.count > 0 -> {
                    val single = Win32Type(type.base, type.pointers, 0)
                    val item = CodeBlock.of("%L + index * %LL", at, element(single).first)
                    builder.addFunction(FunSpec.builder(name).addParameter("index", INT).returns(kotlinType(single)).addStatement("return %L", read(single, item)).build())
                    builder.addFunction(
                        FunSpec.builder(name).addParameter("index", INT).addParameter("value", kotlinType(single)).addStatement("%L", write(single, item)).build()
                    )
                }
                else -> builder.addProperty(
                    PropertySpec.builder(name, kotlinType(type)).mutable(true)
                        .getter(FunSpec.getterBuilder().addStatement("return %L", read(type, at)).build())
                        .setter(
                            FunSpec.setterBuilder().addParameter("value", kotlinType(type)).addStatement("%L", write(type, at)).build()
                        )
                        .apply { if (type.base == "cstr" && type.pointers == 0) contextParameter("stack", STACK) }
                        .build()
                )
            }
        }
    }

    private fun writeInterface(type: Win32Interface): TypeSpec {
        val chain = generateSequence(type) { it.base?.let { base -> interfaces.getValue(base).second } }.toList().asReversed()
        val builder = valueClass(type.name, "address", LONG)
        var slot = 0
        for (owner in chain) for (method in owner.methods) {
            val function = CodeBlock.of("%T.getLong(%T.getLong(address) + %L)", MEMORY, MEMORY, slot++ * 8L)
            builder.addFunction(function(camel(method.name), method, "${owner.name}.${method.name}", function, true))
        }
        val cls = ClassName(pkg, type.name)
        builder.addType(
            TypeSpec.companionObjectBuilder()
                .addProperty(PropertySpec.builder("IID", GUID).initializer("%M(%S)", GUID_OF, type.guid).build())
                .addProperty(PropertySpec.builder("NULL", cls).initializer("%T(0)", cls).build())
                .build()
        )
        return builder.build()
    }

    private fun writeModule() = mapOf("dxgi" to "Dxgi", "d3d12" to "D3D12", "d3d11" to "D3D11").getValue(own.module).let { name -> file(name) {
        val builder = TypeSpec.objectBuilder(name)
        for ((constant, value) in own.constants) {
            val short = constant.removePrefix("${name.uppercase()}_")
            builder.addProperty(PropertySpec.builder(short, INT, KModifier.CONST).initializer("%L", value).build())
        }
        for (library in own.functions.map { it.library }.distinct()) {
            builder.addProperty(
                PropertySpec.builder(camel(pascal(library.removeSuffix(".dll"))), NATIVE_LIBRARY, KModifier.PRIVATE)
                    .delegate("lazy { %T.open(%S) }", NATIVE_LIBRARY, library).build()
            )
        }
        for (function in own.functions) {
            val symbol = function.method.name
            val property = "${camel(symbol)}Address"
            builder.addProperty(
                PropertySpec.builder(property, LONG, KModifier.PRIVATE)
                    .delegate("lazy { %N.symbol(%S) }", camel(pascal(function.library.removeSuffix(".dll"))), symbol).build()
            )
            val kotlin = camel(symbol.removePrefix(name.uppercase()).removePrefix(name).removePrefix("D3D").ifEmpty { symbol })
            builder.addFunction(function(kotlin, function.method, symbol, CodeBlock.of("%N", property), false))
        }
        addType(builder.build())
    } }

    private fun single(type: Win32Type): Win32Field? =
        structs[type.base]?.second?.fields?.singleOrNull()?.takeIf { type.pointers == 0 && it.type.pointers == 0 && it.type.count == 0 && it.type.base in SCALARS }

    private fun returnable(param: Win32Param): Boolean {
        val type = param.type
        if (!param.out || type.count > 0) return false
        return (type.pointers == 2 && (type.base == "void" || type.base in interfaces)) ||
            (type.pointers == 1 && (type.base in enums || type.base in setOf("int", "uint", "bool", "long", "ulong", "nuint")))
    }

    private fun function(name: String, method: Win32Method, operation: String, address: CodeBlock, self: Boolean): FunSpec {
        val builder = FunSpec.builder(name)
        val params = method.params.toMutableList()
        val checked = !method.raw && method.returns.base == "HRESULT" && method.returns.pointers == 0
        val returned = if (checked && params.lastOrNull()?.let(::returnable) == true) params.removeLast() else null
        val returnsStruct = method.returns.pointers == 0 && method.returns.base in structs
        val singleReturn = if (returnsStruct) single(method.returns) else null
        val chars = ArrayList<Char>()
        val args = ArrayList<CodeBlock>()
        var stack = returned != null || singleReturn != null
        if (self) {
            chars += 'J'
            args += CodeBlock.of("address")
        }
        if (returnsStruct) {
            chars += 'J'
            args += CodeBlock.of(if (singleReturn != null) "result" else "result.address")
        }
        val used = HashSet<String>()
        for (param in params) {
            val type = param.type
            val kotlin = camel(param.name).let { if (used.add(it)) it else "${it}${used.size}" }
            val (paramType, arg, char) = when {
                type.count > 0 -> Triple(LONG, CodeBlock.of("%N", kotlin), 'J')
                (type.base == "cstr" || type.base == "wstr") && type.pointers == 0 -> {
                    stack = true
                    val encode = if (type.base == "cstr") CodeBlock.of("%M.utf8(it)", STACK_PROPERTY) else CodeBlock.of("%M.%M(it)", STACK_PROPERTY, UTF16)
                    if (param.optional) Triple(STRING.copy(nullable = true), CodeBlock.of("%N?.let { %L } ?: 0L", kotlin, encode), 'J')
                    else Triple(STRING, CodeBlock.of("%N.let { %L }", kotlin, encode), 'J')
                }
                type.pointers == 1 && (type.base in structs || type.base in interfaces) -> Triple(cls(type.base), CodeBlock.of("%N.address", kotlin), 'J')
                type.pointers > 0 -> Triple(LONG, CodeBlock.of("%N", kotlin), 'J')
                type.base in structs -> {
                    val field = single(type)
                    val size = layout(type.base).first
                    when {
                        field != null -> SCALARS.getValue(field.type.base).let { Triple(it.type, CodeBlock.of("%N", kotlin), it.signature) }
                        size == 8L -> Triple(cls(type.base), CodeBlock.of("%T.getLong(%N.address)", MEMORY, kotlin), 'J')
                        size == 4L -> Triple(cls(type.base), CodeBlock.of("%T.getInt(%N.address)", MEMORY, kotlin), 'I')
                        else -> Triple(cls(type.base), CodeBlock.of("%N.address", kotlin), 'J')
                    }
                }
                type.base in enums -> Triple(cls(type.base), CodeBlock.of("%N.value", kotlin), 'I')
                type.base == "bool" -> Triple(BOOLEAN, CodeBlock.of("if (%N) 1 else 0", kotlin), 'I')
                else -> SCALARS[type.base]?.let { Triple(it.type, CodeBlock.of("%N", kotlin), it.signature) } ?: error("Unknown parameter type ${type.base} in $operation")
            }
            builder.addParameter(kotlin, paramType)
            chars += char
            args += arg
        }
        if (returned != null) {
            chars += 'J'
            args += CodeBlock.of("result")
        }
        val ret = when {
            returnsStruct -> 'J'
            method.returns.pointers > 0 -> 'J'
            method.returns.base == "void" -> 'V'
            else -> scalar(method.returns)!!.signature
        }
        val signature = chars.joinToString("") + "_" + ret
        signatures[signature] = chars.toList() to ret
        val call = CodeBlock.of("call%L(%L, %L)", signature, address, args.joinToCode(", "))
        val result = when {
            returned != null -> {
                val type = returned.type
                val value = when {
                    type.pointers == 2 && type.base in interfaces -> CodeBlock.of("%T(%T.getLong(result))", cls(type.base), MEMORY)
                    type.pointers == 2 -> CodeBlock.of("%T.getLong(result)", MEMORY)
                    else -> read(Win32Type(type.base, 0, 0), CodeBlock.of("result"))
                }
                builder.returns(if (type.pointers == 2) kotlinType(Win32Type(type.base, 1, 0)) else kotlinType(Win32Type(type.base, 0, 0)))
                listOf(CodeBlock.of("val result = %M.allocate(8)", STACK_PROPERTY), CodeBlock.of("%M(%L, %S)", CHECK, call, operation), value)
            }
            singleReturn != null -> {
                builder.returns(SCALARS.getValue(singleReturn.type.base).type)
                listOf(CodeBlock.of("val result = %M.allocate(8)", STACK_PROPERTY), call, read(singleReturn.type, CodeBlock.of("result")))
            }
            returnsStruct -> {
                builder.contextParameter("stack", STACK).returns(cls(method.returns.base))
                listOf(CodeBlock.of("val result = %T.allocate()", cls(method.returns.base)), call, CodeBlock.of("result"))
            }
            checked -> listOf(CodeBlock.of("%M(%L, %S)", CHECK, call, operation))
            method.returns.base == "void" && method.returns.pointers == 0 -> listOf(call)
            method.returns.pointers > 0 -> listOf(call).also { builder.returns(LONG) }
            method.returns.base in enums -> listOf(CodeBlock.of("%T(%L)", cls(method.returns.base), call)).also { builder.returns(cls(method.returns.base)) }
            method.returns.base == "bool" -> listOf(CodeBlock.of("%L != 0", call)).also { builder.returns(BOOLEAN) }
            else -> listOf(call).also { builder.returns(SCALARS.getValue(method.returns.base).type) }
        }
        val unit = builder.build().returnType == UNIT
        if (stack && !(returnsStruct && singleReturn == null)) {
            builder.beginControlFlow(if (unit) "%M" else "return %M", MEMORY_STACK)
            for (statement in result) builder.addStatement("%L", statement)
            builder.endControlFlow()
        } else {
            for (statement in result.dropLast(1)) builder.addStatement("%L", statement)
            builder.addStatement(if (unit) "%L" else "return %L", result.last())
        }
        return builder.build()
    }
}
