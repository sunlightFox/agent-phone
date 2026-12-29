package dev.agentphone.mcp

/** Small JSON implementation kept local so the Android boundary has no parser dependency. */
object JsonCodec {
    private const val DEFAULT_MAX_BYTES = 1_048_576
    private const val DEFAULT_MAX_DEPTH = 64
    fun parse(text: String, maxBytes: Int = DEFAULT_MAX_BYTES, maxDepth: Int = DEFAULT_MAX_DEPTH): Any? {
        require(text.toByteArray(Charsets.UTF_8).size <= maxBytes) { "JSON exceeds size limit" }
        return Parser(text, maxDepth).parse()
    }
    fun stringify(value: Any?): String = buildString { write(value, this) }
    private fun write(value: Any?, out: StringBuilder) { when (value) {
        null -> out.append("null")
        is String -> { out.append('"'); value.forEach { c -> when(c) { '"' -> out.append("\\\""); '\\' -> out.append("\\\\"); '\b' -> out.append("\\b"); '\u000C' -> out.append("\\f"); '\n' -> out.append("\\n"); '\r' -> out.append("\\r"); '\t' -> out.append("\\t"); else -> if (c.code < 0x20) out.append("\\u%04x".format(c.code)) else out.append(c) } }; out.append('"') }
        is Number -> out.append(value.toString())
        is Boolean -> out.append(value)
        is Map<*, *> -> { out.append('{'); value.entries.forEachIndexed { i, e -> if (i > 0) out.append(','); write(e.key.toString(), out); out.append(':'); write(e.value, out) }; out.append('}') }
        is Iterable<*> -> { out.append('['); value.forEachIndexed { i, v -> if (i > 0) out.append(','); write(v, out) }; out.append(']') }
        else -> error("Unsupported JSON value")
    } }
    private class Parser(private val s: String, private val maxDepth: Int) {
        private var i = 0
        fun parse(): Any? { skip(); val result = value(0); skip(); if (i != s.length) fail("Trailing data"); return result }
        private fun value(depth: Int): Any? { if (depth > maxDepth) fail("JSON nesting too deep"); skip(); if (i >= s.length) fail("Unexpected end"); return when (s[i]) {
            '{' -> obj(depth + 1); '[' -> array(depth + 1); '"' -> string(); 't' -> literal("true", true); 'f' -> literal("false", false); 'n' -> literal("null", null); '-', in '0'..'9' -> number(); else -> fail("Unexpected character")
        } }
        private fun obj(depth: Int): Map<String, Any?> {
            i++
            skip()
            val m = linkedMapOf<String, Any?>()
            if (take('}')) return m
            while (true) {
                skip()
                if (i >= s.length || s[i] != '"') fail("Object key required")
                val key = string()
                if (m.containsKey(key)) fail("Duplicate key")
                skip()
                if (!take(':')) fail("Colon required")
                m[key] = value(depth)
                skip()
                if (take('}')) return m
                if (!take(',')) fail("Comma required")
            }
        }
        private fun array(depth: Int): List<Any?> { i++; skip(); val a = mutableListOf<Any?>(); if (take(']')) return a; while (true) { a += value(depth); skip(); if (take(']')) return a; if (!take(',')) fail("Comma required") } }
        private fun string(): String { if (!take('"')) fail("String required"); val b = StringBuilder(); while (i < s.length) { val c = s[i++]; when(c) { '"' -> return b.toString(); '\\' -> { if (i >= s.length) fail("Bad escape"); when(val e=s[i++]) { '"' -> b.append('"'); '\\' -> b.append('\\'); '/' -> b.append('/'); 'b' -> b.append('\b'); 'f' -> b.append('\u000C'); 'n' -> b.append('\n'); 'r' -> b.append('\r'); 't' -> b.append('\t'); 'u' -> { if (i+4 > s.length) fail("Bad unicode"); val h=s.substring(i,i+4); if (!h.matches(Regex("[0-9a-fA-F]{4}"))) fail("Bad unicode"); b.append(h.toInt(16).toChar()); i += 4 }; else -> fail("Bad escape") } }; else -> { if (c.code < 0x20) fail("Control character"); b.append(c) } } }; fail("Unclosed string") }
        private fun number(): Number { val start=i; if (s[i]=='-') i++; if (i >= s.length) fail("Bad number"); if (s[i]=='0') i++ else { if (!s[i].isDigit()) fail("Bad number"); while(i<s.length&&s[i].isDigit()) i++ }; var fraction=false; if(i<s.length&&s[i]=='.'){fraction=true;i++;if(i>=s.length||!s[i].isDigit())fail("Bad number");while(i<s.length&&s[i].isDigit())i++}; if(i<s.length&&(s[i]=='e'||s[i]=='E')){fraction=true;i++;if(i<s.length&&(s[i]=='+'||s[i]=='-'))i++;if(i>=s.length||!s[i].isDigit())fail("Bad exponent");while(i<s.length&&s[i].isDigit())i++}; val raw=s.substring(start,i); return if(fraction) raw.toDouble() else raw.toLongOrNull() ?: raw.toDouble() }
        private fun literal(word:String,v:Any?):Any?{if(!s.startsWith(word,i))fail("Bad literal");i+=word.length;return v}
        private fun skip(){while(i<s.length&&s[i].isWhitespace())i++}; private fun take(c:Char):Boolean{if(i<s.length&&s[i]==c){i++;return true};return false}; private fun fail(m:String):Nothing=throw JsonParseException(m)
    }
}
class JsonParseException(message: String): IllegalArgumentException(message)
