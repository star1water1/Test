package com.novelcharacter.app.pcbridge

import com.novelcharacter.app.data.repository.AgeLinkageConflict
import com.novelcharacter.app.data.repository.LifeDateChoice
import com.novelcharacter.app.data.repository.RelationshipRules
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * **요청 하나의 판정 전부** — 서버 라이브러리를 모르는 자리.
 *
 * ## 왜 이 파일이 있는가
 *
 * ktor 어댑터([BridgeServer])는 `tools/probe_compile.sh`의 `PCBRIDGE_EXCLUDE`에 있어
 * **지역 컴파일 증명이 없다**(ktor가 프로브 클래스패스에 없고, 넣으면 미해석 그림자가 진짜
 * 결함을 덮는다). 그 자리에 판정을 두면 증명 없는 코드가 늘어난다.
 *
 * 그래서 어댑터가 꺼낸 **글자 네 개**(메서드·경로·질의·본문)와 클라이언트 주소를 받아
 * [BridgeResponse]를 돌려주는 함수 하나로 모았다. 인증 차례 · 라우팅 · 상태 코드 · 관문의
 * 사유 꼴이 전부 여기 있고 전부 프로브가 본다. 어댑터에 남는 것은 *꺼내서 넘기고 받아
 * 적는* 일뿐이다.
 *
 * ## 인증을 먼저 보지 않는다 — 그물을 먼저 본다
 *
 * 차례가 판단이다. 토큰을 먼저 보면 **허용되지 않은 선에서 온 요청에도 토큰 대조가 일어나고**,
 * 그 응답 시간 차이가 곧 토큰을 때려 맞히는 쪽의 단서가 된다. 그물이 먼저 막으면 그 선에서는
 * 토큰에 관한 어떤 사실도 새지 않는다.
 */
internal object BridgeHandler {

    /** 어댑터가 그대로 옮길 응답. */
    sealed class BridgeResponse {
        data class Text(val status: Int, val contentType: String, val body: String) : BridgeResponse()
        data class Bytes(val status: Int, val contentType: String, val file: File) : BridgeResponse()
    }

    private const val JSON = "application/json; charset=utf-8"
    private const val HTML = "text/html; charset=utf-8"
    private const val CSS = "text/css; charset=utf-8"
    private const val JS = "application/javascript; charset=utf-8"

    /**
     * 요청 하나를 처리한다.
     *
     * @param clientIp 접속해 온 쪽의 주소. 어댑터가 소켓에서 꺼낸 그대로 넘긴다.
     * @param interfaces 지금 이 기기의 인터페이스. 어댑터가 [BridgeAddresses]로 매 요청 뜬다
     *   (캐시하면 케이블이 꽂히고 빠진 사실을 놓친다).
     */
    suspend fun handle(
        method: String,
        path: String,
        query: Map<String, String>,
        body: String,
        clientIp: String?,
        presentedToken: String?,
        settings: BridgeSettingsStore.BridgeSettings,
        interfaces: List<BridgeAccessPolicy.LocalInterface>,
        data: BridgeData
    ): BridgeResponse {
        // ── ① 그물 ──
        when (val v = BridgeAccessPolicy.decide(clientIp, interfaces, settings.mode)) {
            is BridgeAccessPolicy.Verdict.Deny -> return denied(v.reason)
            is BridgeAccessPolicy.Verdict.Allow -> Unit
        }

        // ── ② 토큰 ──
        if (!BridgeToken.matches(settings.token, presentedToken)) {
            return json(401, JSONObject().put("message", "접속 주소가 올바르지 않습니다."))
        }

        // ── ③ 라우팅 ──
        return when (val route = Route.of(method, path, query, body)) {
            Route.Shell -> BridgeResponse.Text(200, HTML, BridgeWeb.html(settings.token))

            is Route.Asset -> when (route.name) {
                "app.css" -> BridgeResponse.Text(200, CSS, BridgeWeb.CSS)
                "app.js" -> BridgeResponse.Text(200, JS, BridgeWeb.JS)
                // 허용 목록과 이 분기가 갈리면 자산이 조용히 404가 된다 — enum이 아니라
                // 글자라 컴파일러가 못 보므로, 여기서 사유를 내어 눈에 띄게 한다.
                else -> json(500, JSONObject().put("message", "자산 이름이 서버와 맞지 않습니다."))
            }

            Route.Novels -> BridgeResponse.Text(200, JSON, data.novelsJson())

            is Route.Characters -> BridgeResponse.Text(200, JSON, data.charactersJson(route.novelId))

            is Route.CharacterGet -> {
                val j = data.characterJson(route.characterId)
                if (j == null) json(404, JSONObject().put("message", "그 캐릭터가 없습니다."))
                else BridgeResponse.Text(200, JSON, j)
            }

            is Route.CharacterSave -> saveResponse(data.save(route.characterId, route.body))

            is Route.SupplementNext ->
                BridgeResponse.Text(200, JSON, data.supplementNextJson(route.novelId, route.afterCharacterId))

            is Route.RelationshipsGet -> {
                val j = data.relationshipsJson(route.characterId)
                if (j == null) json(404, JSONObject().put("message", "그 캐릭터가 없습니다."))
                else BridgeResponse.Text(200, JSON, j)
            }

            is Route.RelationshipAdd ->
                relationshipResponse(data.saveRelationship(route.characterId, null, route.body))

            is Route.RelationshipUpdate ->
                relationshipResponse(
                    data.saveRelationship(route.characterId, route.relationshipId, route.body)
                )

            is Route.RelationshipDelete ->
                deleteResponse(
                    data.deleteRelationship(route.characterId, route.relationshipId, route.body)
                )

            is Route.Image -> when (val r = data.image(route.characterId, route.imageId)) {
                is BridgeData.ImageOutcome.Found ->
                    BridgeResponse.Bytes(200, contentTypeOf(r.file.name), r.file)
                BridgeData.ImageOutcome.NotFound ->
                    json(404, JSONObject().put("message", "그 그림이 없습니다."))
                // **막힌 것은 없는 것과 다르다** (R-39 · R-17). 바이트는 나가지 않지만
                // 사유는 나간다 — 화면이 "사라졌다"로 읽지 않게 하는 것이 이 구분의 값이다.
                BridgeData.ImageOutcome.Blocked ->
                    json(403, JSONObject().put("message", "앱 저장소 밖에 있는 그림은 PC로 보내지 않습니다."))
            }

            is Route.BadRequest ->
                json(400, JSONObject().put("message", "요청에 적힌 값이 올바르지 않습니다.").put("what", route.what))

            Route.Unknown -> json(404, JSONObject().put("message", "그 주소는 없습니다."))
        }
    }

    /** 그물 거절. 사유마다 다른 문구를 낸다 — "왜 안 되는가"를 모르면 고칠 수 없다. */
    private fun denied(reason: BridgeAccessPolicy.Reason): BridgeResponse {
        val message = when (reason) {
            BridgeAccessPolicy.Reason.NOT_TETHERED ->
                "지금은 케이블로 연결한 PC만 받습니다. 와이파이로 쓰려면 앱 설정에서 바꾸십시오."
            BridgeAccessPolicy.Reason.NOT_SAME_LINK ->
                "폰과 같은 연결에 있지 않습니다. 같은 와이파이에 두거나 케이블로 연결하십시오."
            BridgeAccessPolicy.Reason.UNDETERMINED ->
                "연결을 가릴 수 없어 받지 않았습니다. 케이블이나 와이파이를 다시 연결해 주십시오."
        }
        return json(403, JSONObject().put("message", message).put("reason", reason.name))
    }

    /**
     * 저장 결과를 응답으로.
     *
     * **관문은 409로 낸다.** 400(잘못된 요청)이 아니다 — 요청은 올바르고, 사용자가 정해야
     * 할 것이 남아 있다는 뜻이다. 화면은 `gate` 값으로 어느 관문인지 가른다.
     */
    private fun saveResponse(outcome: BridgeData.SaveOutcome): BridgeResponse = when (outcome) {
        is BridgeData.SaveOutcome.Saved -> json(
            200,
            JSONObject()
                .put("id", outcome.characterId)
                // 화면에 없던 값이 몇 개 남았는가 — 유실은 막았으니 **존재를 알린다**(원칙 04).
                .put("preserved", outcome.preserved)
                .put("keptGlobal", outcome.keptGlobal)
                .put("updatedColorFields", JSONObject(outcome.updatedColorFields))
                .put("phoneKept", outcome.phoneKept)
                .put("differing", JSONArray(outcome.differing))
                .put("formChanged", outcome.formChanged)
                .put("base", outcome.base)
        )

        is BridgeData.SaveOutcome.Conflicted -> {
            val arr = JSONArray()
            for (c in outcome.conflicts) {
                arr.put(JSONObject().put("key", c.key).put("label", c.label).put("phone", c.now).put("pc", c.sent)
                    .put("placeable", c.placeable))
            }
            json(409, JSONObject().put("gate", BridgeForm.GATE_CONFLICT).put("items", arr))
        }

        BridgeData.SaveOutcome.Busy ->
            json(409, JSONObject().put("message", "휴대폰에서 같은 캐릭터를 저장하고 있습니다. 잠시 뒤 다시 저장해 주십시오."))

        BridgeData.SaveOutcome.NotFound -> json(404, JSONObject().put("message", "그 캐릭터가 없습니다."))

        is BridgeData.SaveOutcome.BadBody ->
            json(400, JSONObject().put("message", when (outcome.what) {
                "base" -> "이 화면은 앱이 바뀌기 전에 열렸습니다. 고친 내용을 따로 적어 두고 화면을 새로 고쳐 주십시오."
                "novel" -> "고른 작품이 휴대폰에서 지워졌습니다. 다른 작품을 골라 주십시오."
                else -> "보낸 내용을 읽지 못했습니다."
            }).put("what", outcome.what))

        is BridgeData.SaveOutcome.Restricted -> {
            val arr = JSONArray()
            for ((fd, tokens) in outcome.violations) {
                val t = JSONArray()
                for (x in tokens) t.put(x)
                arr.put(JSONObject().put("field", fd.name).put("tokens", t))
            }
            json(409, JSONObject().put("gate", "restricted").put("violations", arr))
        }

        is BridgeData.SaveOutcome.LifeDates -> {
            val arr = JSONArray()
            for (question in outcome.questions) {
                val choices = JSONArray()
                for (choice in LifeDateChoice.entries) {
                    choices.put(JSONObject().put("value", choice.name)
                        .put("title", outcome.text.title(question, choice))
                        .put("effect", outcome.text.effect(question, choice))
                        .put("enabled", choice != LifeDateChoice.MOVE_EVENT || question.moveBlocked == null))
                }
                arr.put(JSONObject().put("key", question.key).put("people", outcome.text.people(question))
                    .put("events", outcome.text.events(question)).put("choices", choices))
            }
            json(409, JSONObject().put("gate", BridgeForm.GATE_LIFE_DATES).put("questions", arr))
        }

        is BridgeData.SaveOutcome.AgeConflict ->
            json(409, JSONObject().put("gate", "ageLinkage").put("conflict", ageJson(outcome.conflict)))

        is BridgeData.SaveOutcome.CrossUniverseLoss ->
            json(
                409,
                JSONObject().put("gate", "crossUniverse")
                    .put("universeId", outcome.universeId)
                    .put("summary", outcome.summary)
            )
    }

    /**
     * 관계 저장 결과를 응답으로.
     *
     * **막힌 것은 409다**(저장 관문들과 같은 축). 요청은 올바르고 사용자가 고쳐야 할 것이
     * 남아 있다는 뜻이며, 화면은 `reason` 값으로 무엇을 고치면 되는지 가른다.
     *
     * **사유마다 문구가 다른 것이 요점이다.** 겹침과 *"세력이 그 자리를 쓰고 있다"*는 고칠
     * 자리가 아예 다르다 — 앞은 이 화면에서 유형이나 상대를 고치면 되고, 뒤는 세력 쪽
     * 소속을 고쳐야 한다. 한 문구로 접으면 사용자가 이 화면을 계속 두드린다(R-17과 같은 축).
     */
    private fun relationshipResponse(outcome: BridgeData.RelationshipOutcome): BridgeResponse =
        when (outcome) {
            is BridgeData.RelationshipOutcome.Saved ->
                json(200, JSONObject().put("id", outcome.relationshipId))

            BridgeData.RelationshipOutcome.CharacterNotFound ->
                json(404, JSONObject().put("message", "그 캐릭터가 없습니다."))

            BridgeData.RelationshipOutcome.RelationshipNotFound ->
                json(404, JSONObject().put("message", "그 관계가 없습니다."))

            is BridgeData.RelationshipOutcome.BadBody ->
                json(
                    400,
                    JSONObject().put("message", "보낸 내용을 읽지 못했습니다.")
                        .put("what", outcome.what)
                )

            BridgeData.RelationshipOutcome.OtherNotFound ->
                json(404, JSONObject().put("message", "상대로 고른 인물이 없습니다."))

            BridgeData.RelationshipOutcome.DifferentUniverse -> json(
                409,
                JSONObject().put("gate", BridgeRelationships.GATE)
                    .put("reason", "differentUniverse")
                    .put("message", "세계관이 다른 인물과는 관계를 맺지 않습니다.")
            )

            BridgeData.RelationshipOutcome.NotInserted -> json(
                409,
                JSONObject().put("gate", BridgeRelationships.GATE)
                    .put("reason", "notInserted")
                    .put("message", "같은 관계가 이미 있어 더하지 못했습니다.")
            )

            is BridgeData.RelationshipOutcome.Rejected -> json(
                409,
                JSONObject().put("gate", BridgeRelationships.GATE)
                    .put("reason", outcome.rejection.name)
                    .put("message", rejectionMessage(outcome))
                    .put(
                        "blocking",
                        outcome.blocking?.let { blockingJson(it) } ?: JSONObject.NULL
                    )
            )
        }

    /** 막은 사유의 화면 문구. 고칠 자리를 말하는 것이 이 문구의 일이다. */
    private fun rejectionMessage(outcome: BridgeData.RelationshipOutcome.Rejected): String =
        when (outcome.rejection) {
            RelationshipRules.Rejection.SELF_REFERENCE ->
                "같은 인물끼리는 관계를 맺지 않습니다."

            RelationshipRules.Rejection.UNKNOWN_TYPE ->
                "이 세계관에 없는 관계 유형입니다. 목록에서 골라 주십시오."

            RelationshipRules.Rejection.BAD_INTENSITY ->
                "관계 강도는 ${RelationshipRules.MIN_INTENSITY}에서 " +
                    "${RelationshipRules.MAX_INTENSITY} 사이로 적어 주십시오."

            RelationshipRules.Rejection.AUTOMATIC_ROW -> automaticMessage(outcome.blocking?.factionName)

            RelationshipRules.Rejection.AUTOMATIC_OVERLAP ->
                automaticOverlapMessage(outcome.blocking?.factionName)

            RelationshipRules.Rejection.DUPLICATE ->
                "같은 관계가 이미 있습니다. 바뀌는 것이 없어 저장하지 않았습니다."

            RelationshipRules.Rejection.OVERLAP ->
                "같은 자리를 쓰는 관계가 이미 있습니다. 그 관계를 고치거나 유형을 바꿔 주십시오."
        }

    /**
     * 세력 자동 관계를 손대려 할 때.
     *
     * **세력 이름을 아는 경우와 모르는 경우를 가른다** — 이름이 있으면 어디를 고치면 되는지
     * 말할 수 있고, 없으면 말할 수 없는 것을 말하지 않는다.
     */
    private fun automaticMessage(factionName: String?): String =
        if (factionName.isNullOrBlank()) {
            "세력 소속에서 자동으로 생긴 관계라 PC에서 고치지 않습니다. 앱의 세력 화면에서 소속을 고쳐 주십시오."
        } else {
            "'" + factionName + "' 소속에서 자동으로 생긴 관계라 PC에서 고치지 않습니다. " +
                "앱의 세력 화면에서 소속을 고쳐 주십시오."
        }

    private fun automaticOverlapMessage(factionName: String?): String =
        if (factionName.isNullOrBlank()) {
            "같은 자리를 세력 자동 관계가 쓰고 있습니다. 앱의 세력 화면에서 소속을 확인해 주십시오."
        } else {
            "같은 자리를 '" + factionName + "' 소속의 자동 관계가 쓰고 있습니다. " +
                "앱의 세력 화면에서 소속을 확인해 주십시오."
        }

    /** 길을 막은 관계 — *"무엇이 막았는가"*를 보여 주지 않으면 사용자가 고칠 수 없다. */
    private fun blockingJson(v: BridgeRelationships.RelationshipView): JSONObject = JSONObject()
        .put("id", v.id)
        .put("otherCharacterName", v.otherCharacterName)
        .put("type", v.type)
        .put("arrow", v.arrow)
        .put("readOnly", v.readOnly)
        .put("factionName", v.factionName ?: JSONObject.NULL)

    /**
     * 관계 삭제 결과를 응답으로.
     *
     * **확인 전에는 409다.** 삭제는 되돌리기 어렵고 관계 변화 이력이 외래키 `CASCADE`로
     * 함께 사라지므로, 그 수를 싣고 한 번 멈춘다(설계 9-4).
     */
    private fun deleteResponse(outcome: BridgeData.RelationshipDeleteOutcome): BridgeResponse =
        when (outcome) {
            BridgeData.RelationshipDeleteOutcome.Deleted ->
                json(200, JSONObject().put("deleted", true))

            BridgeData.RelationshipDeleteOutcome.CharacterNotFound ->
                json(404, JSONObject().put("message", "그 캐릭터가 없습니다."))

            BridgeData.RelationshipDeleteOutcome.RelationshipNotFound ->
                json(404, JSONObject().put("message", "그 관계가 없습니다."))

            is BridgeData.RelationshipDeleteOutcome.Automatic -> json(
                409,
                JSONObject().put("gate", BridgeRelationships.GATE)
                    .put("reason", RelationshipRules.Rejection.AUTOMATIC_ROW.name)
                    .put("message", automaticMessage(outcome.factionName))
            )

            is BridgeData.RelationshipDeleteOutcome.NeedsConfirm -> json(
                409,
                JSONObject().put("gate", BridgeRelationships.GATE_DELETE)
                    .put("historyCount", outcome.historyCount)
            )
        }

    private fun ageJson(c: AgeLinkageConflict): JSONObject = JSONObject()
        .put("inputAge", c.inputAge)
        .put("inputBirthYear", c.inputBirthYear)
        .put("currentStdYear", c.currentStdYear)
        .put("expectedAge", c.expectedAge)
        .put("suggestedBirthYear", c.suggestedBirthYear)
        .put("suggestedStdYear", c.suggestedStdYear)
        .put("affectedCharacterCount", c.affectedCharacterCount)

    private fun json(status: Int, o: JSONObject) = BridgeResponse.Text(status, JSON, o.toString())

    /**
     * 파일 이름으로 내보낼 종류를 고른다.
     *
     * 모르는 확장자는 `application/octet-stream`이다 — 브라우저가 그림으로 그리려 하지 않고
     * 내려받기로 둔다. 추측해서 그림 종류를 붙이면 그림이 아닌 파일을 그림이라고 말하게 된다.
     */
    private fun contentTypeOf(name: String): String {
        val lower = name.lowercase()
        return when {
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".gif") -> "image/gif"
            lower.endsWith(".heic") -> "image/heic"
            lower.endsWith(".heif") -> "image/heif"
            lower.endsWith(".bmp") -> "image/bmp"
            else -> "application/octet-stream"
        }
    }
}
