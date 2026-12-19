package com.mika.browser
import org.json.JSONObject
import org.json.JSONArray
import org.json.JSONTokener
object NativeCore {
    init { System.loadLibrary("mika_core") }
    @JvmStatic external fun resolve(input: String, engine: String): String
    @JvmStatic external fun command(request: String): String
    fun call(op: String, vararg args: Pair<String, Any>): Any = JSONTokener(command(JSONObject().apply { put("op",op); args.forEach { (k,v) -> put(k,v) } }.toString())).nextValue()
    fun obj(op: String, vararg args: Pair<String, Any>): JSONObject = call(op,*args) as JSONObject
    fun array(op: String, vararg args: Pair<String, Any>): JSONArray = call(op,*args) as JSONArray
}
