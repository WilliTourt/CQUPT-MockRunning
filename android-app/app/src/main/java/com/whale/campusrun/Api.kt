/*
 * 重邮智慧体育 API 客户端（协议逆向自小程序 wx13b7520eb7351f4f）
 * 作者：蓝色大肥鱼 🐟
 */
package com.whale.campusrun

import android.os.Build
import org.json.JSONObject
import java.io.BufferedWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 重邮智慧体育 API 客户端。
 *
 * 协议逆向自小程序 wx13b7520eb7351f4f，详见 refs/FINDINGS.md。
 * 无签名、无加密，全部明文 JSON，认证只靠 header: token。
 *
 * 刻意只用 HttpURLConnection + org.json —— 零第三方依赖，工程好维护。
 */
class Api {

    companion object {
        const val BASE = "https://sport.cqupt.edu.cn/new_wxapp"
        const val POINT_BATCH = 8      // 与小程序 globalData.pointCount 一致

        /** 目标小程序的 appid，Referer 里要用。 */
        const val APPLET_ID = "wx13b7520eb7351f4f"

        /**
         * 微信小程序的 User-Agent。
         *
         * 设备相关字段（Android 版本 / 机型 / Build.ID）取自真机，
         * MMWEBID 按 openid 派生，其余是微信客户端常数。
         */
        private fun buildUa(openid: String): String {
            val rel = Build.VERSION.RELEASE.orEmpty().ifEmpty { "12" }
            val model = Build.MODEL.orEmpty().ifEmpty { "Android" }
            val buildId = Build.ID.orEmpty().ifEmpty { "SKQ1.211006.001" }
            // MMWEBID 是微信给每个账号分的一个内部数字 id，
            // 按 openid 派生：同一个人永远一样，不同人不同。
            val webId = (openid.hashCode().toLong() and 0x7FFFFFFFL) % 9000 + 1000
            return "Mozilla/5.0 (Linux; Android $rel; $model Build/$buildId; wv) " +
                    "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 " +
                    "Chrome/107.0.5304.141 Mobile Safari/537.36 " +
                    "XWEB/5075 MMWEBSDK/20220903 MMWEBID/$webId " +
                    "MicroMessenger/8.0.28.2240(0x28001C35) WeChat/arm64 Weixin " +
                    "NetType/WIFI Language/zh_CN ABI/arm64 MiniProgramEnv/android"
        }

        /**
         * wx.request 会自动带 Referer，指着小程序自己的页面骨架。
         * 缺这一条的请求，在服务器看来就不是从小程序发出来的。
         */
        private fun buildReferer(): String =
            "https://servicewechat.com/$APPLET_ID/0/page-frame.html"
    }

    var token: String = ""
    var lastError: String = ""

    /** 只用来派生 UA 里的 MMWEBID（同一个人稳定、不同人不同）。 */
    private var openid: String = ""

    /** 每次请求的原始记录，用于调试和事后复盘。 */
    val trace = ArrayList<String>()

    fun reset(openid: String) {
        this.openid = openid
        token = ""
        trace.clear()
        trace.add("=== 新会话 openid=${mask(openid)} ===")
    }

    // ---------------------------------------------------------------- 基础

    fun get(path: String, params: Map<String, String> = emptyMap(), useToken: Boolean = true): JSONObject? {
        val qs = params.entries
            .filter { it.value.isNotEmpty() }
            .joinToString("&") { enc(it.key) + "=" + enc(it.value) }
        val sep = if (path.contains("?")) "&" else "?"
        val url = BASE + path + (if (qs.isEmpty()) "" else sep + qs)
        return call("GET", url, null, useToken)
    }

    fun post(path: String, body: String?, useToken: Boolean = true): JSONObject? =
        call("POST", BASE + path, body, useToken)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun call(method: String, urlStr: String, body: String?, useToken: Boolean): JSONObject? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 20000
                readTimeout = 30000
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("User-Agent", buildUa(openid))
                setRequestProperty("Referer", buildReferer())
                if (useToken && token.isNotEmpty()) setRequestProperty("token", token)
            }
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""

            trace.add("$method $urlStr  body=${body?.let { truncate(it) } ?: "-"}  → $code ${truncate(text)}")

            if (code !in 200..299) {
                lastError = "HTTP $code: ${truncate(text)}"
                return null
            }
            JSONObject(text)
        } catch (e: Exception) {
            lastError = "${e.javaClass.simpleName}: ${e.message}"
            trace.add("$method $urlStr  → 异常 ${lastError}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    // ---------------------------------------------------------------- 业务

    /** wxCode 留空即可，只要有 openid —— 见小程序 handleRefreshToken 分支。 */
    fun checkBinding(openid: String, phoneType: String = "PC_Windows"): JSONObject? =
        get(
            "/wxUnifyId/checkBinding",
            mapOf("wxCode" to "", "openid" to openid, "phoneType" to phoneType),
            useToken = false
        )

    fun getRule() = get("/setting/getRule")
    fun getPlayground() = get("/place/getPlayground")

    /**
     * 区域多边形来源。注意：小程序里那个 /areaModel/listAll/{x} 实测返回空对象，
     * 真正的多边形在 /area/getAllArea。返回的每一项带 placeCode + areaFuncCode +
     * areaPointList。
     */
    fun getAllArea() = get("/area/getAllArea")

    /** areaFuncCode 字典：dkq=打卡区 dzwl=电子围栏 jpq=禁跑区 */
    fun getAreaFunc() = get("/areaFunc/getFunc")

    /** 成绩汇总，字段：sportsResultNo / placeName / distance / duration / isValid / reason */
    fun getSportsResult() = get("/sportsResult/list")

    fun getAreaModelList(x: Int = 0) = get("/areaModel/listAll/$x")
    fun getPointsByNo(placeCode: String) = get("/sportPoint/listAll/$placeCode")
    fun getRecordInfo(no: String) = get("/sportRecord/info/$no")
    fun getRecordPage(page: Int = 1, size: Int = 8) = get("/sportRecord/mobile/list/$page/$size")

    fun startSport(placeName: String, placeCode: String): JSONObject? {
        // 逆向自 chunk_12.appservice.js：body 就这两个字段，data 直接是 sportRecordNo 字符串
        val body = JSONObject().apply {
            put("placeName", placeName)
            put("placeCode", placeCode)
        }
        return post("/sportRecord/sport/start2", body.toString())
    }

    fun uploadPoints(recordNo: String, points: List<JSONObject>): JSONObject? {
        val arr = org.json.JSONArray()
        points.forEach { arr.put(it) }
        val body = JSONObject().apply {
            put("sportRecordNo", recordNo)
            put("sportPointList", arr)
        }
        return post("/sportRecord/point/saveListByNo", body.toString())
    }

    fun endSport(recordNo: String) = post("/sportRecord/sport/end/$recordNo", null)

    // ---------------------------------------------------------------- 工具

    fun mask(s: String): String =
        if (s.length <= 8) "***" else s.take(4) + "****" + s.takeLast(4)

    fun truncate(s: String, n: Int = 300): String =
        if (s.length <= n) s else s.substring(0, n) + "...(${s.length}B)"
}

/** 业务响应包一层，方便判断 code == 10200。 */
class Resp(val ok: Boolean, val code: String, val msg: String, val data: Any?) {
    companion object {
        fun of(j: JSONObject?): Resp {
            if (j == null) return Resp(false, "-1", "网络异常", null)
            val code = j.optString("code", "?")
            // 去掉 JSONObject 返回的字符串引号
            val data = j.opt("data")
            return Resp(code == "10200", code, j.optString("msg", ""), data)
        }
    }
}
