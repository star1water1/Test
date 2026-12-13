package com.novelcharacter.app.excel

import androidx.room.withTransaction
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TemporalValueKind
import com.novelcharacter.app.data.repository.TemporalBackupSnapshot
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Content
import com.novelcharacter.app.data.repository.TemporalRecordRepository.RecordEdit
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.data.repository.TemporalSubject
import com.novelcharacter.app.data.repository.canRecordUse
import com.novelcharacter.app.excel.TemporalRecordSheet.Column
import com.novelcharacter.app.excel.TemporalRecordSheet.Unreadable
import com.novelcharacter.app.excel.TemporalSheetMerge.Addition
import com.novelcharacter.app.excel.TemporalSheetMerge.Change
import com.novelcharacter.app.excel.TemporalSheetMerge.Conflict
import com.novelcharacter.app.excel.TemporalSheetMerge.Rejection
import com.novelcharacter.app.excel.TemporalSheetMerge.Request
import com.novelcharacter.app.util.ImagePathMatch
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import java.util.UUID

/** Reviews a file's record sheet against this database and carries out what the review allows. Both use [review]. */
internal class TemporalSheetImport(private val db: AppDatabase) {
    /** [base] is what the file was exported from, or null when it is missing or damaged. */
    data class Source(
        val rows: List<TemporalSheetMerge.Row>, val base: TemporalBackupSnapshot?, val damagedBase: Boolean = false,
        /** Why the rows were left unread, or null. */
        val unread: String? = null
    )

    /** What the author decided after the preview. Without a decision nothing is restored and every conflict is held. */
    data class Choices(val restoreAll: Boolean = false, val accepted: Set<Conflict> = emptySet())

    /** A new record with everything it refers to found. */
    data class Ready(val source: Addition, val target: Target, val time: Time, val value: Value)

    data class Review(
        val requests: List<Request>,
        val conflicts: List<Conflict>,
        val additions: List<Ready>,
        /** New rows whose character or item is brought by another sheet of the same file. */
        val arriving: Int,
        val rejections: List<Rejection>,
        val unchanged: Int,
        val absent: Int,
        /** Records an empty app could take over as a whole. */
        val restorable: Int
    ) {
        val needsDecision: Boolean get() = conflicts.isNotEmpty() || restorable > 0
        val updatedRows: Int get() = requests.mapTo(hashSetOf()) { it.change.row.line }.size
    }

    data class Applied(val added: Int, val updated: Int, val disagreeing: Int)

    private val records = TemporalRecordRepository(db)

    /**
     * [character] finds the character a new row names, or throws [Unreadable] when the name is ambiguous. With [preview]
     * the other sheets have not been applied yet, so what cannot be found may still arrive with them.
     */
    suspend fun review(
        source: Source, accepted: Set<Conflict>, preview: Boolean, imagePath: (String) -> String,
        character: suspend (TemporalSheetMerge.Row) -> Character?
    ): Review = db.withTransaction {
        val stored = records.backupSnapshot()
        val restorable = source.base?.takeIf { preview && stored.isEmpty && it.records.isNotEmpty() }
        val current = restorable ?: stored
        val plan = TemporalSheetMerge.plan(source.base, current, source.rows, accepted)
        val rejections = plan.rejections.toMutableList()
        // Before a restore there is nothing stored to check against; the same checks run again when it is applied.
        val requests = if (restorable != null) plan.requests else allowed(plan.requests, preview, imagePath, rejections)
        val resolver = Resolver(current, requests, preview, imagePath, character)
        for (addition in plan.additions) {
            try {
                resolver.read(addition)
            } catch (problem: Unreadable) {
                rejections.add(Rejection(addition.row.line, checkNotNull(problem.message)))
            }
        }
        Review(requests, plan.conflicts, resolver.place(), resolver.arriving, rejections.sortedBy { it.line },
            plan.unchanged + resolver.known, plan.absent, restorable?.records?.size ?: 0)
    }

    private suspend fun allowed(
        requests: List<Request>, preview: Boolean, imagePath: (String) -> String, rejections: MutableList<Rejection>
    ): List<Request> {
        val moves = requests.mapNotNull { it.change as? Change.MoveOccurrence }.associate { it.basisCode to it.date }
        val blocked = if (moves.isEmpty()) emptySet() else records.blockedMoves(moves)
        return requests.filter { request ->
            val problem = when (val change = request.change) {
                is Change.MoveOccurrence ->
                    if (change.basisCode in blocked) "새 날짜가 적어 둔 앞뒤 순서와 맞지 않습니다. 그 기록의 시간 근거에서 순서를 먼저 고쳐 주세요" else null
                is Change.SetValue -> records.editSource(change.code)
                    ?.let { valueProblem(it.owner.characterId, it.subject, change.value, preview, imagePath) } ?: outOfReach(change.code)
                is Change.SetNote -> outOfReach(change.code)
                is Change.SetWithdrawn -> outOfReach(change.code)
                is Change.MoveRecord -> outOfReach(change.code)
            }
            if (problem != null) rejections.add(Rejection(request.change.row.line, problem))
            problem == null
        }
    }

    private suspend fun outOfReach(code: String): String? =
        if (records.editSource(code) == null) "이 항목이 지금 캐릭터의 세계관에 없어 고칠 수 없습니다" else null

    private suspend fun valueProblem(
        characterId: Long, subject: TemporalSubject, value: Value, preview: Boolean, imagePath: (String) -> String
    ): String? {
        if (!subject.accepts(value)) return "이 항목에 적을 수 없는 값입니다"
        if (subject.aspect != TemporalAspect.IMAGE || value !is Value.Text || preview) return null
        val path = ImagePathMatch.canonical(imagePath(value.raw))
        return if (records.imageChoices(characterId).any { ImagePathMatch.canonical(it) == path }) null
        else "이 캐릭터에 없는 이미지입니다. 앱에서 이미지를 먼저 추가해 주세요"
    }

    /** Records written for one character and one date happened together, so a new change shares one occurrence. */
    private inner class Resolver(
        private val current: TemporalBackupSnapshot, requests: List<Request>, private val preview: Boolean,
        private val imagePath: (String) -> String, private val character: suspend (TemporalSheetMerge.Row) -> Character?
    ) {
        private val bases = current.bases.associateBy { it.code }
        private val owners = current.records.groupBy { it.fact.characterCode }
        private val moved = requests.mapNotNull { it.change as? Change.MoveOccurrence }.associate { it.basisCode to it.date }
        private val contexts = hashMapOf<Long, TemporalRecordRepository.ChangeContext>()
        private val slots = linkedMapOf<Triple<Long, String?, Date?>, MutableList<Slot>>()
        private val waiting = mutableListOf<Found>()
        private val seen = hashSetOf<List<Any?>>()
        var arriving = 0
            private set
        var known = 0
            private set

        private inner class Slot(val code: String, val isNew: Boolean) {
            val taken = hashSetOf<Pair<String, Phase>>()
        }

        private inner class Found(
            val source: Addition, val target: Target, val subject: TemporalSubject, val calendar: String?, val value: Value,
            val basis: TemporalBasis?
        )

        suspend fun read(addition: Addition) {
            val row = addition.row
            val owner = character(row)
            if (owner == null) {
                if (!preview) throw Unreadable("캐릭터 '${row[Column.CHARACTER].ifEmpty { row[Column.CHARACTER_CODE] }}'을(를) 찾을 수 없습니다")
                arriving++
                return
            }
            val context = contexts.getOrPut(owner.id) { checkNotNull(records.changeContext(owner.id)) }
            val subject = subject(context, row)
            if (subject == null) {
                if (!preview) throw Unreadable("항목 '${row[Column.ITEM].ifEmpty { row[Column.ITEM_KEY] }}'을(를) 이 캐릭터의 세계관에서 찾을 수 없습니다")
                arriving++
                return
            }
            valueProblem(owner.id, subject, addition.value, preview, imagePath)?.let { throw Unreadable(it) }
            val value = addition.value.let {
                if (subject.aspect == TemporalAspect.IMAGE && it is Value.Text) Value.Text(imagePath(it.raw)) else it
            }
            val basis = if (addition.atPeriodEnd) null else row[Column.TIME_CODE].takeIf { it.isNotEmpty() }?.let { occurrence(it, addition, context) }
            val calendar = basis?.calendarCode ?: calendar(context, row[Column.CALENDAR], required = addition.atPeriodEnd || addition.date != null)
            val found = Found(addition, Target(owner.id, subject), subject, calendar, value, basis)
            val twin = twin(owner, found)
            if (twin != null || !seen.add(listOf(owner.id, subject.id, addition.kind, addition.phase, addition.atPeriodEnd,
                    addition.date, calendar, value, row[Column.NOTE], basis?.code))) {
                known++
                if (twin != null && !addition.atPeriodEnd) slot(found, twin.code)
                return
            }
            waiting.add(found)
        }

        private fun subject(context: TemporalRecordRepository.ChangeContext, row: TemporalSheetMerge.Row): TemporalSubject? {
            val key = row[Column.ITEM_KEY]
            return when (TemporalRecordSheet.aspect(row.cells)) {
                TemporalAspect.NAME -> TemporalSubject.NAME
                TemporalAspect.IMAGE -> TemporalSubject.IMAGE
                TemporalAspect.FIELD -> {
                    val fields = context.subjects.filter { it.aspect == TemporalAspect.FIELD }
                    if (key.isNotEmpty()) return fields.firstOrNull { it.key == key }
                    val named = fields.filter { it.field.name.trim() == row[Column.ITEM] }
                    if (named.size > 1) throw Unreadable("'${row[Column.ITEM]}'이라는 항목이 여럿입니다. '항목키' 칸을 함께 적어 주세요")
                    named.singleOrNull()
                }
            }
        }

        private suspend fun occurrence(code: String, addition: Addition, context: TemporalRecordRepository.ChangeContext): TemporalBasis {
            val basis = bases[code]?.takeIf { it.kind == TemporalBasisKind.OCCURRENCE }
                ?: throw Unreadable("시간코드 '$code'에 해당하는 때가 이 앱에 없습니다. 새로운 때라면 '시간코드' 칸을 비워 주세요")
            val date = basis.year?.let { Date(it, basis.month, basis.day) }
            if (addition.date != date && !(code in moved && moved[code] == addition.date)) {
                throw Unreadable("시간코드가 가리키는 때와 날짜가 다릅니다. 다른 때의 기록이라면 '시간코드' 칸을 비워 주세요")
            }
            val calendar = addition.row[Column.CALENDAR]
            if (calendar.isNotEmpty() && context.calendars.none { it.code == basis.calendarCode && it.name.trim() == calendar }) {
                throw Unreadable("시간코드가 가리키는 때와 시간축이 다릅니다. 다른 때의 기록이라면 '시간코드' 칸을 비워 주세요")
            }
            val event = db.temporalRecordDao().eventBasis(code)?.eventId?.let { db.timelineDao().getEventById(it) }
            if (event != null && !db.canRecordUse(event, context.scope.universeId, context.scope.novelId)) {
                throw Unreadable("다른 세계관의 사건 때로 기록할 수 없습니다. '시간코드' 칸을 비워 주세요")
            }
            return basis
        }

        private fun calendar(context: TemporalRecordRepository.ChangeContext, name: String, required: Boolean): String? {
            val work = context.workCalendar
            if (name.isEmpty()) {
                if (work == null && required) throw Unreadable("시간축을 적거나 앱에서 작품의 시간축을 먼저 정해 주세요")
                return work?.code
            }
            val named: List<TemporalCalendar> = context.calendars.filter { it.name.trim() == name }
            return (named.singleOrNull() ?: named.firstOrNull { it.code == work?.code })?.code ?: throw Unreadable(
                if (named.isEmpty()) "시간축 '$name'이(가) 이 앱에 없습니다. 앱에서 먼저 만들어 주세요"
                else "이름이 '$name'인 시간축이 여럿입니다. 작품의 시간축으로 정한 뒤 다시 가져와 주세요"
            )
        }

        /** The same statement already recorded, so importing one file twice adds nothing. */
        private fun twin(owner: Character, found: Found): TemporalBasis? = owners[owner.code].orEmpty().firstNotNullOfOrNull { row ->
            val fact = row.fact
            val basis = bases.getValue(fact.basisCode)
            val same = row.hasCharacterReference && !fact.withdrawn && fact.aspect == found.subject.aspect &&
                (fact.aspect != TemporalAspect.FIELD || row.fieldReference?.key == found.subject.key) &&
                fact.kind == found.source.kind && fact.phase == found.source.phase &&
                (basis.kind == TemporalBasisKind.PERIOD_END) == found.source.atPeriodEnd &&
                (if (found.basis != null) basis.code == found.basis.code
                else basis.calendarCode == found.calendar && basis.year?.let { Date(it, basis.month, basis.day) } == found.source.date) &&
                fact.rawText == (found.value as? Value.Text)?.raw && fact.valueKind == when (found.value) {
                    is Value.Text -> TemporalValueKind.TEXT
                    Value.Unknown -> TemporalValueKind.UNKNOWN
                    else -> TemporalValueKind.CLEAR
                } && TemporalRecordSheet.same(Column.NOTE, fact.note, found.source.row[Column.NOTE])
            basis.takeIf { same }
        }

        private fun slot(found: Found, existing: String?): Slot {
            val place = found.subject.id to found.source.phase
            val group = slots.getOrPut(Triple(found.target.characterId, found.calendar, found.source.date)) { mutableListOf() }
            val slot = if (existing != null) group.firstOrNull { it.code == existing } ?: Slot(existing, isNew = false).also { group.add(it) }
            else group.firstOrNull { place !in it.taken } ?: Slot(UUID.randomUUID().toString(), isNew = true).also { group.add(it) }
            slot.taken.add(place)
            return slot
        }

        fun place(): List<Ready> = waiting.map { found ->
            val phase = found.source.phase
            val time = if (found.source.atPeriodEnd) Time.PeriodEnd(checkNotNull(found.calendar), checkNotNull(found.source.date)) else {
                val slot = slot(found, found.basis?.code)
                if (slot.isNew) Time.NewOccurrence(slot.code, found.calendar, found.source.date, phase) else Time.Occurrence(slot.code, phase)
            }
            Ready(found.source, found.target, time, found.value)
        }
    }

    /** Runs in the import's transaction, on a review made in that same transaction. */
    suspend fun apply(review: Review, imagePath: (String) -> String): Applied = db.withTransaction {
        val touched = linkedSetOf<String>()
        suspend fun edit(code: String, change: (TemporalRecordRepository.RecordEditSource) -> RecordEdit) {
            val source = checkNotNull(records.editSource(code))
            records.applyRecordEdit(records.planRecordEdit(source, change(source)), keepConflict = true)
            touched.add(code)
        }
        val changes = review.requests.map { it.change }
        val moves = changes.filterIsInstance<Change.MoveOccurrence>()
        if (moves.isNotEmpty()) records.moveOccurrences(moves.associate { it.basisCode to it.date })
        val (restored, withdrawn) = changes.filterIsInstance<Change.SetWithdrawn>().partition { !it.withdrawn }
        for (change in restored) edit(change.code) { RecordEdit.Restore }
        for (change in changes) when (change) {
            is Change.SetValue -> edit(change.code) { source ->
                val value = change.value
                RecordEdit.CorrectValue(if (source.subject.aspect == TemporalAspect.IMAGE && value is Value.Text) Value.Text(imagePath(value.raw)) else value,
                    source.entry.record.note)
            }
            is Change.SetNote -> edit(change.code) { RecordEdit.CorrectValue(it.entry.value, change.note) }
            is Change.MoveRecord -> edit(change.code) { RecordEdit.CorrectPeriodDate(change.date) }
            is Change.MoveOccurrence, is Change.SetWithdrawn -> Unit
        }
        for (change in withdrawn) edit(change.code) { RecordEdit.Withdraw }
        for (addition in review.additions) {
            val code = UUID.randomUUID().toString()
            records.create(code, addition.target, addition.source.kind,
                Content(addition.time, addition.value, addition.source.row.cells[Column.NOTE].orEmpty()), keepConflict = true)
            touched.add(code)
        }
        Applied(review.additions.size, review.updatedRows, records.disagreeing(touched))
    }
}
