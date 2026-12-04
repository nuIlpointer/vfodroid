package com.bandscope.sdr.plugin

import com.bandscope.sdr.nativebridge.JrOperationReception
import com.bandscope.sdr.nativebridge.JrReceivedMessage
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class ServiceInfoCardModel(
    val id: String,
    val timestamp: String,
    val receptions: Long,
    val line: String,
    val section: String,
    val direction: String,
    val cause: String,
    val status: String,
    val description: String,
    val englishLines: List<String>,
    val extraFields: List<Pair<String, String>>,
)

data class NoticeCardModel(
    val id: String,
    val receptions: Long,
    val noticeNumber: String,
    val trainNumber: String,
    val section: String,
    val noticeText: String,
    val extraFields: List<Pair<String, String>>,
)

object JrDataFormatter {
    val RAW_BINARY_FIELDS = setOf("UnassignedBytes", "TextBytes")

    private val prettyJson = Json { prettyPrint = true }
    private val displayTimeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MM/dd HH:mm:ss")

    fun formatTimestampShort(iso: String?): String {
        val raw = iso?.trim().orEmpty()
        if (raw.isEmpty()) return "--"

        val zone = ZoneId.systemDefault()
        runCatching {
            val zdt = Instant.parse(raw).atZone(zone)
            return displayTimeFormatter.format(zdt)
        }
        runCatching {
            val zdt = OffsetDateTime.parse(raw).atZoneSameInstant(zone)
            return displayTimeFormatter.format(zdt)
        }
        runCatching {
            val ldt = LocalDateTime.parse(raw)
            return displayTimeFormatter.format(ldt)
        }
        return raw.replace('T', ' ').substringBefore('.')
    }

    fun kindLabelJa(kind: String): String = when (kind) {
        "ServiceInformation" -> "旅客一斉情報"
        "OperationSummary" -> "運行表"
        "Notice" -> "運転通告"
        "Registration" -> "列車登録"
        "Presence" -> "在線通知"
        "CallSetup" -> "発呼制御"
        "ChannelActivity" -> "波使用状況"
        "MessageDirectory" -> "配信目録"
        "Transfer" -> "データ伝送"
        "Unsupported" -> "未対応電文"
        else -> kind
    }

    fun fieldLabelJa(field: String): String = when (field) {
        "Line" -> "路線"
        "From" -> "起点"
        "To" -> "終点"
        "Direction" -> "方面"
        "Cause" -> "原因"
        "ServiceStatus" -> "運転状況"
        "Description" -> "詳細"
        "NoticeText" -> "通告本文"
        "NoticeNumber" -> "通告番号"
        "Category" -> "種別コード"
        "Layout" -> "書式"
        "TargetMode" -> "対象種別"
        "IssuedAtBytes" -> "発令時刻"
        "FromStationCode" -> "起点駅コード"
        "ToStationCode" -> "終点駅コード"
        "CallAddress" -> "呼出アドレス"
        "NumberState" -> "番号状態"
        "CallCabCode" -> "運転台コード"
        "CallResultCode" -> "応答コード"
        "CallSetupStep" -> "接続段階"
        "Channel" -> "チャンネル"
        "Frequency" -> "周波数"
        "ChannelStatus" -> "波状態"
        "Serial" -> "通番"
        "CabRole" -> "運転台種別"
        "ControlIdentifier" -> "制御識別"
        "ToAll" -> "一斉送信"
        "RecordKind" -> "記録種別"
        "DataKind" -> "データ種別"
        "TrainNumber" -> "列番"
        "VehicleSeries" -> "形式"
        "VehicleNumber" -> "車号"
        "StationCode" -> "駅コード"
        "LineCode" -> "線区コード"
        "RadioNumber" -> "無線番号"
        "ClassCode" -> "種別"
        "Formation" -> "編成"
        "MessageIds" -> "配信ID"
        "RelatedMessage" -> "関連ID"
        "DestinationCodes" -> "宛先"
        "LineCount" -> "路線数"
        "Subtype" -> "副種別"
        "CabFlags" -> "運転台フラグ"
        "VehicleKind" -> "車種"
        "DispatchNotice" -> "指令通知"
        "NumberPhase" -> "番号位相"
        "NumberPrefix" -> "番号前置"
        "UnassignedBytes" -> "未解析バイト"
        "TextBytes" -> "テキストバイト"
        else -> field
    }

    fun formatFieldValue(field: String, value: String): String = when (field) {
        "Frequency" -> {
            val hz = value.toLongOrNull()
            if (hz != null && hz > 0L) "%.5f MHz".format(hz / 1_000_000.0) else value
        }
        "ToAll", "DispatchNotice" -> when (value) {
            "1" -> "あり"
            "0" -> "なし"
            else -> value
        }
        else -> value
    }

    fun parseServiceInformation(rec: JrReceivedMessage): ServiceInfoCardModel {
        val msg = rec.message
        val values = LinkedHashMap<String, String>()
        val englishLines = ArrayList<String>()
        val extraFields = ArrayList<Pair<String, String>>()

        val primaryKeys = setOf(
            "Line", "From", "To", "Direction", "Cause", "ServiceStatus", "Description",
        )

        for (f in msg.fields) {
            if (f.field in RAW_BINARY_FIELDS) continue
            val v = f.value.trim()
            if (f.field in primaryKeys) {
                if (v.isNotEmpty()) {
                    values[f.field] = v
                }
            } else if (v.isNotEmpty()) {
                extraFields += fieldLabelJa(f.field) to formatFieldValue(f.field, v)
            }
            val en = f.english?.trim().orEmpty()
            if (en.isNotEmpty()) {
                englishLines += "${fieldLabelJa(f.field)}: $en"
            }
        }

        val from = values["From"].orEmpty()
        val to = values["To"].orEmpty()
        val section = when {
            from.isNotEmpty() && to.isNotEmpty() -> "$from 〜 $to"
            from.isNotEmpty() -> from
            else -> to
        }

        return ServiceInfoCardModel(
            id = msg.identity,
            timestamp = formatTimestampShort(msg.timestamp),
            receptions = rec.receptions,
            line = values["Line"].orEmpty(),
            section = section,
            direction = values["Direction"].orEmpty(),
            cause = values["Cause"].orEmpty(),
            status = values["ServiceStatus"].orEmpty(),
            description = values["Description"].orEmpty(),
            englishLines = englishLines,
            extraFields = extraFields,
        )
    }

    fun parseNotice(rec: JrReceivedMessage): NoticeCardModel {
        val msg = rec.message
        val values = LinkedHashMap<String, String>()
        val extraFields = ArrayList<Pair<String, String>>()
        val primaryKeys = setOf("NoticeNumber", "TrainNumber", "From", "To", "NoticeText")

        for (f in msg.fields) {
            if (f.field in RAW_BINARY_FIELDS) continue
            val v = f.value.trim()
            if (f.field in primaryKeys) {
                if (v.isNotEmpty()) values[f.field] = v
            } else if (v.isNotEmpty()) {
                extraFields += fieldLabelJa(f.field) to formatFieldValue(f.field, v)
            }
        }

        val from = values["From"].orEmpty()
        val to = values["To"].orEmpty()
        val section = when {
            from.isNotEmpty() && to.isNotEmpty() -> "$from 〜 $to"
            from.isNotEmpty() -> from
            else -> to
        }

        return NoticeCardModel(
            id = msg.identity,
            receptions = rec.receptions,
            noticeNumber = values["NoticeNumber"].orEmpty(),
            trainNumber = values["TrainNumber"].orEmpty(),
            section = section,
            noticeText = values["NoticeText"].orEmpty(),
            extraFields = extraFields,
        )
    }

    fun toOperationJson(op: JrOperationReception): String {
        val obj = buildJsonObject {
            put("kind", "OperationSummary")
            put("first_received_at", op.firstReceivedAt)
            put("last_received_at", op.lastReceivedAt)
            put("receptions", op.receptions)
            put("rows", buildJsonArray {
                for (row in op.summary.rows) {
                    add(buildJsonObject {
                        put("line", row.line)
                        row.delayed?.let { put("delayed", it) }
                        row.onLine?.let { put("on_line", it) }
                        put("delay_classes", buildJsonArray {
                            row.delayClasses.forEach { c -> add(JsonPrimitive(c)) }
                        })
                        row.maxDelayMin?.let { put("max_delay_min", it) }
                        row.trainNo?.let { put("train_no", it) }
                    })
                }
            })
        }
        return prettyJson.encodeToString(obj)
    }

    fun toMessageJson(channelLabel: String, rec: JrReceivedMessage): String {
        val msg = rec.message
        val obj = buildJsonObject {
            put("channel", channelLabel)
            put("kind", msg.kind)
            put("identity", msg.identity)
            msg.timestamp?.let { put("timestamp", it) }
            put("receptions", rec.receptions)
            put("fields", buildJsonObject {
                for (f in msg.fields) {
                    if (f.field in RAW_BINARY_FIELDS) continue
                    val en = f.english?.takeIf { it.isNotBlank() }
                    if (en != null) {
                        put(f.field, buildJsonObject {
                            put("value", f.value)
                            put("english", en)
                        })
                    } else {
                        put(f.field, f.value)
                    }
                }
            })
        }
        return prettyJson.encodeToString(obj)
    }
}
