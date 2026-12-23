package dev.ananth.miruro

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode

/** SvelteKit sends one devalue table per layout or route, plus delayed values in separate lines. */
internal object PageData {
    private val mapper = ObjectMapper()
    private val nodes = JsonNodeFactory.instance
    private val absent = nodes.nullNode()
    private const val MAX_RESPONSE = 16 * 1024 * 1024

    fun parse(body: String): JsonNode {
        require(body.length <= MAX_RESPONSE) { "Page too large" }
        val lines = body.lineSequence().filter { it.isNotBlank() }.iterator()
        require(lines.hasNext()) { "Empty response" }
        val envelope = mapper.readTree(lines.next().trimStart('\uFEFF'))
        if (envelope.text("type") == "redirect") return envelope
        require(envelope.path("nodes").isArray) { "No page data" }

        // A chunk can precede another chunk on which it depends.
        val chunks = HashMap<Int, JsonNode>()
        for (line in lines) {
            val chunk = mapper.readTree(line)
            if (chunk.text("type") == "chunk" && chunk.has("data")) {
                chunks[chunk.path("id").asInt(-1)] = chunk.path("data")
            }
        }
        val resolved = HashMap<Int, JsonNode>()
        fun decode(table: JsonNode, level: Int): JsonNode {
            if (!table.isArray || table.isEmpty || level > 12) return absent
            val cache = arrayOfNulls<JsonNode>(table.size())
            fun value(index: Int, depth: Int): JsonNode {
                if (index !in cache.indices || depth > 48) return absent
                cache[index]?.let { return it }
                cache[index] = absent // Avoid loops without returning partially populated nodes.
                val item = table[index]
                fun ref(n: JsonNode): JsonNode = if (n.isIntegralNumber) value(n.asInt(), depth + 1) else n
                val out: JsonNode = when {
                    item.isObject -> nodes.objectNode().also { obj ->
                        item.fields().forEach { (key, v) -> obj.set<JsonNode>(key, ref(v)) }
                    }
                    item.isArray && item.path(0).isTextual -> when (item[0].asText()) {
                        "Promise" -> {
                            val pointer = item.path(1)
                            val id = ref(pointer).asInt(-1).takeIf { it in chunks } ?: pointer.asInt(-1)
                            resolved[id] ?: run {
                                resolved[id] = absent
                                (chunks[id]?.let { decode(it, level + 1) } ?: absent).also { resolved[id] = it }
                            }
                        }
                        "Date", "BigInt", "URL" -> item.path(1)
                        "Object" -> ref(item.path(1))
                        "Set" -> nodes.arrayNode().also { array -> item.drop(1).forEach { array.add(ref(it)) } }
                        else -> absent
                    }
                    item.isArray -> nodes.arrayNode().also { array -> item.forEach { array.add(ref(it)) } }
                    else -> item // A number in a table slot is a literal, never another pointer.
                }
                cache[index] = out
                return out
            }
            return value(0, 0)
        }
        val page = nodes.objectNode()
        for (node in envelope.path("nodes")) {
            val root = decode(node.path("data"), 0)
            if (root is ObjectNode) page.setAll<ObjectNode>(root)
        }
        require(!page.isEmpty) { "No readable page content" }
        return page
    }
}

internal fun JsonNode.stringValue(): String? =
    if (isTextual || isNumber) asText().trim().takeIf { it.isNotEmpty() } else null

internal fun JsonNode.text(vararg fields: String): String? =
    fields.firstNotNullOfOrNull { path(it).stringValue() }

internal fun JsonNode.array(name: String): List<JsonNode> =
    path(name).takeIf { it.isArray }?.toList().orEmpty()
