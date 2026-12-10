package opm.build

/**
 * Minimal resources.arsc writer: one package (0x7f), one type ("drawable"), default
 * configuration only, every entry a file path string. Resource ids are 0x7f01NNNN.
 */
object ArscEncoder {
    data class Result(val bytes: ByteArray, val ids: Map<String, Int>)

    fun encode(packageName: String, drawables: List<Pair<String, String>>): Result {
        val ids = LinkedHashMap<String, Int>()
        drawables.forEachIndexed { i, (name, _) -> ids["drawable/$name"] = 0x7f010000 or i }

        val globalPool = StringPool.encode(drawables.map { it.second })
        val typePool = StringPool.encode(listOf("drawable"))
        val keyPool = StringPool.encode(drawables.map { it.first })
        val n = drawables.size

        // ResTable_typeSpec
        val spec = LeBuffer().u16(0x0202).u16(16).u32(16 + 4 * n).u8(1).u8(0).u16(0).u32(n)
        repeat(n) { spec.u32(0) }

        // ResTable_type with a 64-byte all-default ResTable_config
        val configSize = 64
        val headerSize = 20 + configSize
        val entriesStart = headerSize + 4 * n
        val entrySize = 8 + 8
        val type = LeBuffer().u16(0x0201).u16(headerSize).u32(entriesStart + entrySize * n)
            .u8(1).u8(0).u16(0).u32(n).u32(entriesStart)
        type.u32(configSize); repeat(configSize - 4) { type.u8(0) }
        repeat(n) { i -> type.u32(i * entrySize) }
        repeat(n) { i ->
            type.u16(8).u16(0).u32(i)                 // ResTable_entry: size, flags, key index
            type.u16(8).u8(0).u8(0x03).u32(i)          // Res_value: string -> global pool[i]
        }

        val pkgHeaderSize = 288
        val name = LeBuffer()
        val chars = packageName.toCharArray()
        require(chars.size < 128)
        for (i in 0 until 128) name.u16(if (i < chars.size) chars[i].code else 0)
        val typeStringsOffset = pkgHeaderSize
        val keyStringsOffset = typeStringsOffset + typePool.size
        val specBytes = spec.toByteArray(); val typeBytes = type.toByteArray()
        val pkgSize = pkgHeaderSize + typePool.size + keyPool.size + specBytes.size + typeBytes.size
        val pkg = LeBuffer().u16(0x0200).u16(pkgHeaderSize).u32(pkgSize).u32(0x7f)
            .bytes(name.toByteArray())
            .u32(typeStringsOffset).u32(1).u32(keyStringsOffset).u32(n).u32(0)
            .bytes(typePool).bytes(keyPool).bytes(specBytes).bytes(typeBytes)

        val pkgBytes = pkg.toByteArray()
        check(pkgBytes.size == pkgSize)
        val total = 12 + globalPool.size + pkgBytes.size
        val table = LeBuffer().u16(0x0002).u16(12).u32(total).u32(1).bytes(globalPool).bytes(pkgBytes)
        return Result(table.toByteArray(), ids)
    }
}
