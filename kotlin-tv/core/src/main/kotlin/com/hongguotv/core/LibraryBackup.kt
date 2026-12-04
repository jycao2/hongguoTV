// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

data class BackupProgress(val series: Series,val episodeId: String,val episodeIndex: Int,val position: Long,val duration: Long,val completed: Boolean,val updatedAt: Long) {
    fun json()=JSONObject().put("series",LibraryBackup.seriesJson(series)).put("episodeId",episodeId).put("episodeIndex",episodeIndex).put("position",position).put("duration",duration).put("completed",completed).put("updatedAt",updatedAt)
}
data class BackupSettings(val quality: Int=1080,val speed: Float=1f,val autoNext: Boolean=true,val type: ContentType=ContentType.COMIC,val frame: VideoFrameMode=VideoFrameMode.FIT,val autoSeason: Boolean=true,val danmaku: Boolean=true,
    val danmakuOpacity: Int=DanmakuPrefs.OPACITY_DEFAULT,val danmakuFont: Int=DanmakuPrefs.FONT_DEFAULT,val danmakuSpeed: Int=DanmakuPrefs.SPEED_DEFAULT,val danmakuRows: Int=DanmakuPrefs.ROWS_DEFAULT,
    val showClock: Boolean=true,val sourceHidden: Boolean=true,val navHidden: Set<String> = setOf("nas"),val feedAutoSwipe: Boolean=false,
    val screensaverMinutes: Int=0,val screensaverStyle: String="classic",val screensaverMuted: Boolean=false,val screensaverMedia: String="",
    val screensaverFit: String="fit",val screensaverInterval: Int=10,val screensaverClockPos: String="mid",
    val softQuality: Int=360,
    // 播放器键位/快进偏好与收藏排序（2026-11-21 查缺补漏）：这些值存在 playback-extras-v1 / native-library-v1 的独立键里，
    // 不在 disk decode 的通用管道里，由 app 侧 provider 在 snapshot 时注入、restore 时回填
    val autoSkip: Boolean=true,val seekStep: Int=10,val fastSpeed: Float=3f,
    val menuKeyAction: String="panel",val dpadUpDownAction: String="panel",val mouseRightAction: String="exit",
    val favoriteSort: String="update",
    // 设置页左栏分类顺序（逗号分隔分类 key，用户 2026-11-25）：空=默认顺序；未知 key 忽略、缺失 key 按默认补齐
    val railOrder: String="",
    // 界面语言（2026-11-26）：zh/tw/en，空=跟随系统。语言是显示偏好、不是设备绑定信息，随备份迁移
    val language: String="",
    /** 观看记录/收藏自动同步到云端（2026-12-04）：默认关=只手动同步；开=前台每 10 分钟静默上传一次。
     *  依赖登录态，但登录凭证本身不进备份，所以这里只记「要不要自动」，换设备恢复后仍需重新登录。 */
    val autoCloudSync: Boolean=false) {
    fun json()=JSONObject().put("quality",quality).put("speed",speed.toDouble()).put("autoNext",autoNext).put("type",type.storedValue).put("frame",frame.name).put("autoSeason",autoSeason).put("danmaku",danmaku)
        .put("danmakuOpacity",danmakuOpacity).put("danmakuFont",danmakuFont).put("danmakuSpeed",danmakuSpeed).put("danmakuRows",danmakuRows).put("showClock",showClock).put("sourceHidden",sourceHidden)
        .put("navHidden",JSONArray(navHidden.filter { it in LibraryBackup.NAV_KEYS }.sorted())).put("feedAutoSwipe",feedAutoSwipe)
        .put("screensaverMinutes",screensaverMinutes).put("screensaverStyle",screensaverStyle).put("screensaverMuted",screensaverMuted).put("screensaverMedia",screensaverMedia)
        .put("screensaverFit",screensaverFit).put("screensaverInterval",screensaverInterval).put("screensaverClockPos",screensaverClockPos)
        .put("softQuality",softQuality)
        .put("autoSkip",autoSkip).put("seekStep",seekStep).put("fastSpeed",fastSpeed.toDouble())
        .put("menuKeyAction",menuKeyAction).put("dpadUpDownAction",dpadUpDownAction).put("mouseRightAction",mouseRightAction)
        .put("favoriteSort",favoriteSort)
        .put("railOrder",railOrder)
        .put("language",language)
        .put("autoCloudSync",autoCloudSync)
}

/** 待机屏保档位（用户 2026-11-19）：分钟数，0=关闭；非播放页空闲超过设定时长后盖全屏时钟。
 *  风格（用户 2026-11-19 加）：classic 经典墨夜 / neon 霓虹都市 / stars 星河流光 / breath 晨雾呼吸
 *  / clockgold 仿真时钟·墨金 / clockdawn 仿真时钟·晨白（用户 2026-11-23 加，指针实时走动的自绘表盘）
 *  / custom 自定义媒体（手机快传上传的图片、动图、视频）。 */
object ScreenSaverPrefs {
    val LEVELS = listOf(5, 10, 15)
    /** key to 名称；顺序即跑马灯筛选顺序。 */
    val STYLES = listOf("classic" to "经典墨夜","neon" to "霓虹都市","stars" to "星河流光","breath" to "晨雾呼吸","clockgold" to "仿真时钟 · 墨金","clockdawn" to "仿真时钟 · 晨白","custom" to "我的素材")
    /** 自定义画面填充方式：fit 适应（整图可见、可能留黑边）/ fill 填充（铺满裁切）
     *  / stretch 拉伸（无视比例强行铺满，画面会变形）/ tile 平铺（图片按原尺寸重复铺满，视频与动图回落为填充）。
     *  （拉伸与平铺为用户 2026-11-25 加） */
    val FITS = listOf("fit" to "适应","fill" to "填充","stretch" to "拉伸","tile" to "平铺")
    /** 轮播换图间隔（秒）。 */
    val INTERVALS = listOf(10, 30, 60)
    /** 屏保时钟位置：居中 / 右上 / 左下 / 右下 / 不显示。
     *  2026-11-23 加「居中」并让内置风格真正跟随该设置（此前内置风格固定居中、设置不生效）。 */
    val CLOCK_POSITIONS = listOf("mid" to "居中","tr" to "右上","bl" to "左下","br" to "右下","off" to "不显示")
    fun normalize(value: Int): Int = if (value in LEVELS) value else 0
    fun label(minutes: Int): String = if (minutes == 0) "关闭" else "$minutes 分钟"
    fun styleName(key: String): String = STYLES.firstOrNull { it.first == key }?.second ?: STYLES[0].second
    fun normalizeStyle(key: String): String = if (STYLES.any { it.first == key }) key else STYLES[0].first
    fun fitName(key: String): String = FITS.firstOrNull { it.first == key }?.second ?: FITS[0].second
    fun normalizeFit(key: String): String = if (FITS.any { it.first == key }) key else FITS[0].first
    fun intervalLabel(seconds: Int): String = "$seconds 秒"
    fun normalizeInterval(value: Int): Int = if (value in INTERVALS) value else INTERVALS[0]
    fun clockPosName(key: String): String = CLOCK_POSITIONS.firstOrNull { it.first == key }?.second ?: CLOCK_POSITIONS[0].second
    fun normalizeClockPos(key: String): String = if (CLOCK_POSITIONS.any { it.first == key }) key else CLOCK_POSITIONS[0].first
}
data class BackupData(val favorites: List<Series>,val history: List<BackupProgress>,val watched: Set<String>,val searches: List<RecentSearch>,val settings: BackupSettings,val later: List<Series> = emptyList(),val hidden: Set<String> = emptySet(),val favoriteGroups: Map<String,String> = emptyMap(),val thirdSources: List<BackupThirdSource> = emptyList(),val thirdHistory: List<BackupThirdHistory> = emptyList(),val thirdFavorites: List<BackupThirdFavorite> = emptyList())

/** 三方片源配置：随主备份一起迁移；恢复时只追加不覆盖。
 *  v2 起新增源类型与元数据字段；缺省值与 v1 一致（type 1 / 全可搜 / 无专用头）。 */
data class BackupThirdSource(
    val name: String,val api: String,
    val type: Int = 1,
    val headers: Map<String,String> = emptyMap(),
    val searchable: Boolean = true,val quickSearch: Boolean = true,val filterable: Boolean = true,
    val categories: List<String> = emptyList(),
    val timeoutSeconds: Int = 0
)

/** 三方片源收藏：随主备份迁移，恢复时按「源接口 + 影片」保留较新的一条。 */
data class BackupThirdFavorite(
    val sourceApi: String,val sourceName: String,val videoId: String,val title: String,val cover: String,
    val episodeIndex: Int,val episodeLabel: String,val positionMs: Long,val updatedAt: Long
) {
    fun json()=JSONObject().put("sourceApi",sourceApi).put("sourceName",sourceName).put("videoId",videoId)
        .put("title",title).put("cover",cover).put("episodeIndex",episodeIndex).put("episodeLabel",episodeLabel)
        .put("positionMs",positionMs).put("updatedAt",updatedAt)
}

/** 三方片源观看记录：随主备份迁移，恢复时按「源接口 + 影片」合并并保留较新的进度。 */
data class BackupThirdHistory(
    val sourceApi: String,val sourceName: String,val videoId: String,val title: String,val cover: String,
    val episodeIndex: Int,val episodeLabel: String,val positionMs: Long,val durationMs: Long,
    val updatedAt: Long,val completed: Boolean
) {
    fun json()=JSONObject().put("sourceApi",sourceApi).put("sourceName",sourceName).put("videoId",videoId)
        .put("title",title).put("cover",cover).put("episodeIndex",episodeIndex).put("episodeLabel",episodeLabel)
        .put("positionMs",positionMs).put("durationMs",durationMs).put("updatedAt",updatedAt).put("completed",completed)
}

object LibraryBackup {
    const val MAX_BYTES=2*1024*1024
    /** 顶部导航栏模块的隐藏键：搜索、排行榜、本地库、收藏、最近观看。
     *  UI 上「收藏」和「最近观看」是「我的」的子 tab，设置里的「我的」开关会同时设置这两个 key。
     *  首页与设置始终显示；本地库与片源默认隐藏，片源独立用 sourceHidden 字段。 */
    val NAV_KEYS=setOf("search","rank","nas","favorite","history")
    const val MAX_THIRD_HISTORY=100
    const val MAX_THIRD_FAVORITES=100
    // 2026-11-27：官网改下发 v1_ 混淆分集 ID，备份恢复不能把它判为非法。
    private val idPattern=Regex("[0-9]{1,30}|v1_[A-Za-z0-9_-]{1,60}")
    private fun id(value: String)=value.also { require(idPattern.matches(it)) { "剧集标识无效" } }
    private fun cleanCover(value: String): String=runCatching {
        val uri=URI(value); val host=uri.host.orEmpty().lowercase()
        value.takeIf { it.length<=2048 && uri.scheme=="https" && uri.userInfo==null && host.isNotEmpty() && !host.contains(':') && !host.matches(Regex("[0-9.]+")) && host!="localhost" && !host.endsWith(".local") && !host.endsWith(".lan") && value.none(Char::isISOControl) }.orEmpty()
    }.getOrDefault("")
    private fun cleanText(value: String,max: Int)=value.map { if(it.isISOControl()) ' ' else it }.joinToString("").take(max)
    fun seriesJson(series: Series)=series.copy(title=cleanText(series.title,200),cover=cleanCover(series.cover),description="",badge=cleanText(series.badge,100),tags=cleanText(series.tags,200)).toJson()
    fun encode(data: BackupData): String {
        val groups=JSONObject()
        data.favoriteGroups.forEach { (key,name) -> val clean=cleanText(name,20); if(clean.isNotBlank()) groups.put(key,clean) }
        val result=JSONObject().put("format","hongguotv.library").put("version",1).put("createdAt",System.currentTimeMillis())
            .put("later",JSONArray(data.later.map(::seriesJson))).put("hidden",JSONArray(data.hidden.toList()))
            .put("favorites",JSONArray(data.favorites.map(::seriesJson))).put("history",JSONArray(data.history.map { it.json() }))
            .put("favoriteGroups",groups)
            .put("thirdSources",JSONArray(data.thirdSources.take(ThirdSourceConfig.MAX).map { source ->
                val item=JSONObject().put("name",cleanText(source.name,40)).put("api",cleanText(source.api,500))
                if(source.type==0) item.put("type",0)
                if(source.headers.isNotEmpty()) item.put("headers",JSONObject(source.headers.entries.take(8).associate { (key,value)-> cleanText(key,40) to cleanText(value,300) }))
                if(!source.searchable) item.put("searchable",false)
                if(!source.quickSearch) item.put("quickSearch",false)
                if(!source.filterable) item.put("filterable",false)
                if(source.categories.isNotEmpty()) item.put("categories",JSONArray(source.categories.take(40).map { cleanText(it,20) }))
                if(source.timeoutSeconds>0) item.put("timeoutSeconds",source.timeoutSeconds.coerceAtMost(60))
                item
            }))
            .put("thirdHistory",JSONArray(data.thirdHistory.take(MAX_THIRD_HISTORY).map { hit -> JSONObject()
                .put("sourceApi",cleanText(hit.sourceApi,500)).put("sourceName",cleanText(hit.sourceName,40))
                .put("videoId",cleanText(hit.videoId,80)).put("title",cleanText(hit.title,200)).put("cover",cleanText(hit.cover,2048))
                .put("episodeIndex",hit.episodeIndex.coerceIn(0,100_000)).put("episodeLabel",cleanText(hit.episodeLabel,60))
                .put("positionMs",hit.positionMs.coerceAtLeast(0)).put("durationMs",hit.durationMs.coerceAtLeast(0))
                .put("updatedAt",hit.updatedAt.coerceAtLeast(0)).put("completed",hit.completed)
            }))
            .put("thirdFavorites",JSONArray(data.thirdFavorites.take(MAX_THIRD_FAVORITES).map { fav -> JSONObject()
                .put("sourceApi",cleanText(fav.sourceApi,500)).put("sourceName",cleanText(fav.sourceName,40))
                .put("videoId",cleanText(fav.videoId,80)).put("title",cleanText(fav.title,200)).put("cover",cleanText(fav.cover,2048))
                .put("episodeIndex",fav.episodeIndex.coerceIn(0,100_000)).put("episodeLabel",cleanText(fav.episodeLabel,60))
                .put("positionMs",fav.positionMs.coerceAtLeast(0)).put("updatedAt",fav.updatedAt.coerceAtLeast(0))
            }))
            .put("watched",JSONArray(data.watched.intersect((data.favorites.map { it.id }+data.history.map { it.series.id }).toSet()).take(500)))
            .put("searches",JSONArray(SearchHistory.encode(data.searches.map { it.copy(query=cleanText(it.query,80)) }))).put("settings",data.settings.json()).toString()
        require(result.toByteArray(Charsets.UTF_8).size<=MAX_BYTES) { "备份超过 2 MB 限制" }
        return result
    }
    private fun JSONObject.number(key: String,max: Long): Long {
        val value=get(key); require(value is Number) { "数值字段无效" }
        val decimal=value.toDouble(); val integer=value.toLong()
        require(decimal.isFinite() && decimal==integer.toDouble() && integer in 0..max) { "数值范围无效" }; return integer
    }
    private fun JSONObject.string(key: String,max: Int): String {
        val value=get(key); require(value is String && value.length<=max && value.none(Char::isISOControl)) { "文字字段无效" }; return value
    }
    private fun JSONObject.rows(key: String,max: Int): List<JSONObject> {
        val array=getJSONArray(key); require(array.length()<=max) { "记录数量超过上限" }
        return (0 until array.length()).map { array.getJSONObject(it) }
    }
    private fun series(o: JSONObject): Series = Series(id(o.string("id",30)),o.string("title",200).also { require(it.isNotBlank()) },cleanCover(o.string("cover",2048)),"",o.string("badge",100),o.string("tags",200))
    fun decode(value: String): BackupData {
        // 用户可能用记事本/Notepad++ 改过后另存为 UTF-8 with BOM，剥离 BOM 再解析避免误判「备份格式无效」
        val v=value.trim().removePrefix("\uFEFF")
        require(v.toByteArray(Charsets.UTF_8).size<=MAX_BYTES) { "备份超过 2 MB 限制" }
        var depth=0; var quoted=false; var escaped=false
        v.forEach { c ->
            if(escaped) escaped=false
            else if(quoted && c=='\\') escaped=true
            else if(c=='"') quoted=!quoted
            else if(!quoted) { if(c=='{' || c=='[') { depth++; require(depth<=12) { "备份结构过深" } }; if(c=='}' || c==']') depth-- }
        }
        val o=JSONObject(v)
        require(o.getString("format")=="hongguotv.library" && o.number("version",1)==1L) { "不支持的备份格式或版本" }
        val later=if(o.has("later")) o.rows("later",100).map(::series) else emptyList()
        require(later.distinctBy { it.id }.size==later.size) { "稍后看包含重复剧集" }
        val hidden=if(o.has("hidden")) o.getJSONArray("hidden") else JSONArray()
        require(hidden.length()<=500)
        val hiddenIds=(0 until hidden.length()).map { id(hidden.getString(it)) }.toSet()
        val favorites=o.rows("favorites",500).map(::series)
        val groupsJson=o.optJSONObject("favoriteGroups")
        val favoriteGroups=mutableMapOf<String,String>()
        if(groupsJson!=null) {
            require(groupsJson.length()<=500) { "分组数量超过上限" }
            groupsJson.keys().forEach { key ->
                val name=groupsJson.get(key)
                require(name is String && name.isNotBlank() && name.length<=20 && name.none(Char::isISOControl)) { "分组名称无效" }
                favoriteGroups[id(key)]=name
            }
        }
        val history=o.rows("history",200).map { row ->
            val duration=row.number("duration",604_800_000)
            BackupProgress(series(row.getJSONObject("series")),id(row.string("episodeId",64)),row.number("episodeIndex",100_000).toInt(),row.number("position",604_800_000).let { if(duration>0) minOf(it,duration) else it },duration,row.get("completed").also { require(it is Boolean) } as Boolean,row.number("updatedAt",4_102_444_800_000))
        }
        require(favorites.distinctBy { it.id }.size==favorites.size && history.distinctBy { it.series.id }.size==history.size) { "备份包含重复剧集" }
        val watched=o.getJSONArray("watched"); require(watched.length()<=500)
        val watchedIds=(0 until watched.length()).map { id(watched.getString(it)) }.toSet()
        val searches=o.rows("searches",20).map { row -> RecentSearch(row.string("query",80).also { require(it.isNotBlank()) },ContentType.entries.firstOrNull { it.storedValue==row.getString("type") } ?: error("搜索类型无效")) }
        val settings=o.getJSONObject("settings")
        val quality=settings.number("quality",1080).toInt(); require(quality in PlaybackQuality.options)
        val speed=settings.get("speed"); require(speed is Number && speed.toFloat() in PlaybackSpeed.options)
        val autoNext=settings.get("autoNext"); require(autoNext is Boolean)
        val type=ContentType.entries.firstOrNull { it.storedValue==settings.getString("type") } ?: error("内容类型无效")
        val frame=VideoFrameMode.entries.firstOrNull { it.name==settings.getString("frame") } ?: error("画面模式无效")
        val autoSeason=settings.optBoolean("autoSeason",true)
        val danmaku=settings.optBoolean("danmaku",true)
        val danmakuOpacity=DanmakuPrefs.opacity(settings.optInt("danmakuOpacity",DanmakuPrefs.OPACITY_DEFAULT))
        val danmakuFont=DanmakuPrefs.font(settings.optInt("danmakuFont",DanmakuPrefs.FONT_DEFAULT))
        val danmakuSpeed=DanmakuPrefs.speed(settings.optInt("danmakuSpeed",DanmakuPrefs.SPEED_DEFAULT))
        val danmakuRows=DanmakuPrefs.rows(settings.optInt("danmakuRows",DanmakuPrefs.ROWS_DEFAULT))
        val showClock=settings.optBoolean("showClock",true)
        // 旧备份没有该字段时按默认「隐藏」处理（片源与本地库默认隐藏）
        val sourceHidden=settings.optBoolean("sourceHidden",true)
        // 导航模块显隐：只认已知模块键，未知值忽略；旧备份没有该字段时默认隐藏本地库
        val navHidden=runCatching {
            settings.optJSONArray("navHidden")?.let { rows ->
                (0 until rows.length()).mapNotNull { rows.optString(it).takeIf { key -> key in NAV_KEYS } }.toSet()
            } ?: setOf("nas")
        }.getOrDefault(setOf("nas"))
        // 自由刷剧自动下滑：旧备份没有该字段时默认关闭（用户 2026-11-18）
        val feedAutoSwipe=settings.optBoolean("feedAutoSwipe",false)
        // 待机屏保档位：旧备份没有该字段时默认关闭（用户 2026-11-19）
        val screensaverMinutes=ScreenSaverPrefs.normalize(settings.optInt("screensaverMinutes",0))
        val screensaverStyle=ScreenSaverPrefs.normalizeStyle(settings.optString("screensaverStyle","classic"))
        val screensaverMuted=settings.optBoolean("screensaverMuted",false)
        // 指定的屏保画面（文件名，逗号分隔多选）：空=轮播全部素材；文件被删时回落轮播（2026-11-19）
        val screensaverMedia=settings.optString("screensaverMedia","").take(2000)
        // 画面填充 / 轮播间隔 / 角标位置：旧备份缺字段时给默认值（2026-11-19）
        val screensaverFit=ScreenSaverPrefs.normalizeFit(settings.optString("screensaverFit","fit"))
        val screensaverInterval=ScreenSaverPrefs.normalizeInterval(settings.optInt("screensaverInterval",10))
        val screensaverClockPos=ScreenSaverPrefs.normalizeClockPos(settings.optString("screensaverClockPos","mid"))
        // bvc2 软解清晰度上限：旧备份没有该字段时默认 360P（2026-11-21）
        val softQuality=PlaybackQuality.normalizeSoft(settings.optInt("softQuality",360))
        // 播放器键位/快进偏好与收藏排序：旧备份缺字段回落默认；非法值一律回落默认（与 app 侧常量保持一致）
        val autoSkip=settings.optBoolean("autoSkip",true)
        val seekStep=settings.optInt("seekStep",10).takeIf { it in listOf(10,15,30,60) } ?: 10
        val fastSpeed=settings.optDouble("fastSpeed",3.0).toFloat().takeIf { it in listOf(2f,3f,4f) } ?: 3f
        val menuKeyAction=settings.optString("menuKeyAction","panel").takeIf { it in listOf("panel","episodes","danmaku") } ?: "panel"
        val dpadUpDownAction=settings.optString("dpadUpDownAction","panel").takeIf { it in listOf("panel","switch") } ?: "panel"
        val mouseRightAction=settings.optString("mouseRightAction","exit").takeIf { it in listOf("exit","play","episodes","hud","panel") } ?: "exit"
        val favoriteSort=settings.optString("favoriteSort","update").takeIf { it in listOf("update","watch","name") } ?: "update"
        // 设置页左栏分类顺序：旧备份缺字段时空串（=默认顺序）；只保留已知 key 由 app 侧过滤（2026-11-25）
        val railOrder=settings.optString("railOrder","").take(300)
        // 界面语言：旧备份缺字段时空串（=跟随系统）；非法值回落空串
        val language=settings.optString("language","").takeIf { it in L10n.SUPPORTED || it==L10n.FOLLOW_SYSTEM } ?: L10n.FOLLOW_SYSTEM
        // 自动同步到云端：旧备份没有该字段时默认关（=保持原有的手动同步行为）
        val autoCloudSync=settings.optBoolean("autoCloudSync",false)
        // 三方源：旧备份没有该字段时静默为空；非法接口直接跳过，不影响整体恢复。
        // v2 字段（type/headers/元数据）缺失时回落 v1 默认值，新旧备份双向兼容
        val thirdSources=if(o.has("thirdSources")) o.rows("thirdSources",ThirdSourceConfig.MAX).mapNotNull { row ->
            val api=runCatching { row.string("api",500) }.getOrNull() ?: return@mapNotNull null
            if(!api.startsWith("http")) return@mapNotNull null
            val name=runCatching { row.string("name",40) }.getOrDefault("")
                .ifBlank { api.removePrefix("https://").removePrefix("http://").substringBefore('/') }
            val type=runCatching { row.optInt("type",1) }.getOrDefault(1).let { if(it==0) 0 else 1 }
            val headers=runCatching {
                val obj=row.optJSONObject("headers") ?: return@runCatching emptyMap<String,String>()
                obj.keys().asSequence().take(8).mapNotNull { key ->
                    val value=obj.optString(key).trim()
                    if(key.isNotBlank() && value.isNotEmpty()) cleanText(key,40) to cleanText(value,300) else null
                }.toMap()
            }.getOrDefault(emptyMap())
            val categories=runCatching {
                row.optJSONArray("categories")?.let { rows ->
                    (0 until minOf(rows.length(),40)).mapNotNull { rows.optString(it).takeIf(String::isNotBlank)?.take(20) }
                } ?: emptyList()
            }.getOrDefault(emptyList())
            BackupThirdSource(name,api,type,headers,
                row.optBoolean("searchable",true),row.optBoolean("quickSearch",true),row.optBoolean("filterable",true),
                categories,runCatching { row.optInt("timeoutSeconds",0) }.getOrDefault(0).coerceIn(0,60))
        }.distinctBy { it.api } else emptyList()
        // 三方观看历史：缺字段、类型异常或单条损坏都只影响这一段，绝不拖垮整份备份
        val thirdHistory: List<BackupThirdHistory> = if(o.has("thirdHistory")) runCatching {
            val rows=o.optJSONArray("thirdHistory") ?: return@runCatching emptyList<BackupThirdHistory>()
            (0 until minOf(rows.length(),MAX_THIRD_HISTORY)).mapNotNull { index ->
                runCatching {
                    val row=rows.optJSONObject(index) ?: return@runCatching null
                    val api=row.optString("sourceApi").take(500)
                    val videoId=row.optString("videoId").take(80)
                    if(!api.startsWith("http") || videoId.isBlank()) null else BackupThirdHistory(
                        api,row.optString("sourceName").take(40),videoId,row.optString("title").take(200),
                        row.optString("cover").take(2048),
                        row.optInt("episodeIndex",0).coerceIn(0,100_000),row.optString("episodeLabel").take(60),
                        row.optLong("positionMs",0).coerceIn(0,604_800_000),row.optLong("durationMs",0).coerceIn(0,604_800_000),
                        row.optLong("updatedAt",0).coerceIn(0,4_102_444_800_000),row.optBoolean("completed",false))
                }.getOrNull()
            }
        }.getOrDefault(emptyList()) else emptyList()
        // 三方收藏：缺字段、类型异常或单条损坏都只影响这一段，绝不拖垮整份备份
        val thirdFavorites: List<BackupThirdFavorite> = if(o.has("thirdFavorites")) runCatching {
            val rows=o.optJSONArray("thirdFavorites") ?: return@runCatching emptyList<BackupThirdFavorite>()
            (0 until minOf(rows.length(),MAX_THIRD_FAVORITES)).mapNotNull { index ->
                runCatching {
                    val row=rows.optJSONObject(index) ?: return@runCatching null
                    val api=row.optString("sourceApi").take(500)
                    val videoId=row.optString("videoId").take(80)
                    if(!api.startsWith("http") || videoId.isBlank()) null else BackupThirdFavorite(
                        api,row.optString("sourceName").take(40),videoId,row.optString("title").take(200),
                        row.optString("cover").take(2048),
                        row.optInt("episodeIndex",0).coerceIn(0,100_000),row.optString("episodeLabel").take(60),
                        row.optLong("positionMs",0).coerceIn(0,604_800_000),row.optLong("updatedAt",0).coerceIn(0,4_102_444_800_000))
                }.getOrNull()
            }
        }.getOrDefault(emptyList()) else emptyList()
        return BackupData(favorites,history,watchedIds,searches,BackupSettings(quality,speed.toFloat(),autoNext,type,frame,autoSeason,danmaku,danmakuOpacity,danmakuFont,danmakuSpeed,danmakuRows,showClock,sourceHidden,navHidden,feedAutoSwipe,screensaverMinutes,screensaverStyle,screensaverMuted,screensaverMedia,screensaverFit,screensaverInterval,screensaverClockPos,softQuality,autoSkip,seekStep,fastSpeed,menuKeyAction,dpadUpDownAction,mouseRightAction,favoriteSort,railOrder,language,autoCloudSync),later,hiddenIds,favoriteGroups,thirdSources,thirdHistory,thirdFavorites)
    }
    /** Existing favorites stay first; only newer imported progress replaces a local record. */
    fun merge(local: BackupData,incoming: BackupData,restoreSettings: Boolean): BackupData {
        val favorites=(local.favorites+incoming.favorites).distinctBy { it.id }.take(500)
        val records=local.history.associateBy { it.series.id }.toMutableMap()
        val watched=local.watched.toMutableSet()
        incoming.history.forEach { candidate ->
            val id=candidate.series.id; val prior=records[id]
            if(prior==null || candidate.updatedAt>prior.updatedAt) {
                records[id]=candidate
                if(id in incoming.watched) watched.add(id) else watched.remove(id)
            }
        }
        incoming.watched.filter { id -> id !in records && local.favorites.none { it.id==id } }.forEach { watched.add(it) }
        val history=records.values.sortedByDescending { it.updatedAt }.take(200)
        val retained=(favorites.map { it.id }+history.map { it.series.id }).toSet()
        val favoriteIds=favorites.map { it.id }.toSet()
        val favoriteGroups=(local.favoriteGroups+incoming.favoriteGroups).filterKeys { it in favoriteIds }
        // 三方源：本地优先，只补充备份里新增的接口，同接口不覆盖
        val thirdSources=(local.thirdSources+incoming.thirdSources).distinctBy { it.api }.take(ThirdSourceConfig.MAX)
        // 三方观看历史：同「源接口 + 影片」取进度较新的一条，按时间来排序并截断
        val thirdHistory=(local.thirdHistory+incoming.thirdHistory)
            .groupBy { it.sourceApi to it.videoId }
            .mapNotNull { (_,rows) -> rows.maxByOrNull { it.updatedAt } }
            .sortedByDescending { it.updatedAt }.take(MAX_THIRD_HISTORY)
        // 三方收藏：同「源接口 + 影片」同样保留较新的一条
        val thirdFavorites=(local.thirdFavorites+incoming.thirdFavorites)
            .groupBy { it.sourceApi to it.videoId }
            .mapNotNull { (_,rows) -> rows.maxByOrNull { it.updatedAt } }
            .sortedByDescending { it.updatedAt }.take(MAX_THIRD_FAVORITES)
        return BackupData(favorites,history,watched.intersect(retained).take(500).toSet(),(local.searches+incoming.searches).distinct().take(20),if(restoreSettings) incoming.settings else local.settings,(local.later+incoming.later).distinctBy { it.id }.take(100),(local.hidden+incoming.hidden).take(500).toSet(),favoriteGroups,thirdSources,thirdHistory,thirdFavorites)
    }
}
