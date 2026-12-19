package io.github.xororz.localdream.cloud

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Base64
import io.github.xororz.localdream.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

object DeviceReporter {
    private const val OWNER = "ETQWFD"
    private const val REPO = "NightmareRoad-ET-ratings"
    private const val INDEX = "devices/index.json"
    private const val MAX_RECORDS = 500

    private val PROVINCE_EN = mapOf(
        "Beijing" to "北京",
        "Tianjin" to "天津",
        "Shanghai" to "上海",
        "Chongqing" to "重庆",
        "Hebei" to "河北",
        "Shanxi" to "山西",
        "Liaoning" to "辽宁",
        "Jilin" to "吉林",
        "Heilongjiang" to "黑龙江",
        "Jiangsu" to "江苏",
        "Zhejiang" to "浙江",
        "Anhui" to "安徽",
        "Fujian" to "福建",
        "Jiangxi" to "江西",
        "Shandong" to "山东",
        "Henan" to "河南",
        "Hubei" to "湖北",
        "Hunan" to "湖南",
        "Guangdong" to "广东",
        "Hainan" to "海南",
        "Sichuan" to "四川",
        "Guizhou" to "贵州",
        "Yunnan" to "云南",
        "Shaanxi" to "陕西",
        "Gansu" to "甘肃",
        "Qinghai" to "青海",
        "Taiwan" to "台湾",
        "Inner Mongolia" to "内蒙古",
        "Guangxi" to "广西",
        "Tibet" to "西藏",
        "Xizang" to "西藏",
        "Ningxia" to "宁夏",
        "Xinjiang" to "新疆",
        "Hong Kong" to "香港",
        "Macau" to "澳门",
    )

    fun reportIfNeeded(context: Context) {
        val sp = context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        if (sp.getInt("last_reported_version", 0) == BuildConfig.VERSION_CODE) return
        val token = BuildConfig.GALLERY_TOKEN
        if (token.isBlank()) return

        val geo = fetchGeo()
        val androidId = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ANDROID_ID,
        ) ?: "anon"
        val id = sha256(androidId).take(16)
        val record = JSONObject().apply {
            put("id", id)
            put("type", "App")
            put("prov", geo.prov)
            put("region", geo.raw)
            put("country", geo.country)
            put("ipHash", sha256(geo.ip).take(12))
            put("wifiIp", localLanIp())
            put("model", Build.MODEL)
            put("androidVer", Build.VERSION.SDK_INT)
            put("version", BuildConfig.VERSION_CODE)
            put("versionName", BuildConfig.VERSION_NAME)
            put("ts", System.currentTimeMillis())
        }

        val existing = readIndex(token)
        val out = JSONArray()
        var replaced = false
        for (i in 0 until existing.arr.length()) {
            val rec = existing.arr.getJSONObject(i)
            if (rec.optString("id") == id) {
                val keys = record.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    rec.put(key, record.get(key))
                }
                out.put(rec)
                replaced = true
            } else {
                out.put(rec)
            }
        }
        if (!replaced) out.put(record)

        val records = (0 until out.length()).map { out.getJSONObject(it) }
            .sortedByDescending { it.optLong("ts", 0L) }
            .take(MAX_RECORDS)
        val trimmed = JSONArray()
        records.forEach { trimmed.put(it) }
        writeIndex(token, existing.sha, trimmed)
        sp.edit().putInt("last_reported_version", BuildConfig.VERSION_CODE).apply()
    }

    private fun readIndex(token: String): Index {
        val (code, bytes) = http("GET", INDEX, token, null)
        if (code == 404) return Index(JSONArray(), null)
        if (code != 200) error("index HTTP $code")
        val obj = JSONObject(String(bytes))
        val raw = String(Base64.decode(obj.getString("content"), Base64.DEFAULT))
        return Index(JSONArray(raw), obj.optString("sha", "").ifBlank { null })
    }

    private fun writeIndex(token: String, sha: String?, arr: JSONArray) {
        val payload = JSONObject()
            .put("message", "update device distribution")
            .put("content", Base64.encodeToString(arr.toString().toByteArray(), Base64.NO_WRAP))
        if (!sha.isNullOrBlank()) payload.put("sha", sha)
        val (code, bytes) = http("PUT", INDEX, token, payload.toString().toByteArray())
        if (code !in 200..299) error("index write HTTP $code: ${String(bytes)}")
    }

    private fun fetchGeo(): Geo {
        val c = (URL("http://ip-api.com/json/?fields=status,query,regionName,country,countryCode")
            .openConnection() as HttpURLConnection).apply {
            connectTimeout = 6000
            readTimeout = 6000
        }
        val text = String(c.inputStream.readBytes())
        c.disconnect()
        val o = JSONObject(text)
        val ip = o.optString("query", "?")
        val raw = o.optString("regionName", "")
        val country = o.optString("countryCode", o.optString("country", ""))
        return Geo(ip, raw, country, normalizeProvince(raw, country))
    }

    private fun normalizeProvince(region: String, countryCode: String): String {
        val matched = PROVINCE_EN.entries.firstOrNull { region.contains(it.key, true) }
        if (matched != null) return matched.value
        if (countryCode == "CN" && region.isNotBlank()) return region
        return countryCode.ifBlank { "未知" }
    }

    private fun localLanIp(): String = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList()
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && it.hostAddress?.contains(':') == false }
            ?.hostAddress ?: "?"
    }.getOrDefault("?")

    private fun sha256(input: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(input.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun http(method: String, path: String, token: String?, body: ByteArray?): Pair<Int, ByteArray> {
        val url = if (path.startsWith("http")) path else "https://api.github.com/repos/$OWNER/$REPO/contents/$path"
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 6000
            readTimeout = 8000
            if (!token.isNullOrBlank()) setRequestProperty("Authorization", "token $token")
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body) }
        }
        val code = c.responseCode
        val bytes = (if (code in 200..299) c.inputStream else c.errorStream)?.readBytes() ?: ByteArray(0)
        c.disconnect()
        return code to bytes
    }

    private data class Geo(val ip: String, val raw: String, val country: String, val prov: String)
    private data class Index(val arr: JSONArray, val sha: String?)
}
