package com.minglu.assistant

import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class ChatRecordTest {
    private val gson = Gson()

    @Test fun legacyJsonKeepsFactsAndGainsEmptyConversation() {
        val legacy = """
            {
              "id":"old", "name":"健身卡", "revision":7, "contacted":true,
              "materials":[{"id":"M02", "kind":"付款", "amount":360000, "status":"付款"}]
            }
        """.trimIndent()
        val record = gson.fromJson(legacy, Record::class.java)
        assertEquals("old", record.id)
        assertEquals("健身卡", record.name)
        assertEquals(7L, record.revision)
        assertFalse(record.pinned)
        assertTrue(record.turns.isEmpty())
        assertEquals("等待回复", record.stage)
        assertEquals(360000L, totals(record.materials).getValue("CNY").net)
        assertEquals(record, gson.fromJson(gson.toJson(record), Record::class.java))
    }

    @Test fun namespaceSeparatesGuestsAccountsAndServers() {
        val origin = "https://example.test"
        assertNull(ownerNamespace(origin, null))
        val alice = ownerNamespace(origin, "alice")
        assertNotNull(alice)
        assertEquals(alice, ownerNamespace("$origin/", "alice"))
        assertNotEquals(alice, ownerNamespace(origin, "bob"))
        assertNotEquals(alice, ownerNamespace("https://other.test", "alice"))
        assertThrows(IllegalArgumentException::class.java) { ownerNamespace(origin, " ") }
        assertThrows(IllegalArgumentException::class.java) { ownerNamespace("", "alice") }
    }

    @Test fun savingTurnsDeduplicatesByIdAcrossJsonRoundTrip() {
        val first = SavedTurn(id = "first", question = "能退吗？", answer = "先核对合同")
        val second = first.copy(id = "second")
        val record = Record(pinned = true).includeTurns(listOf(first, first))
        val loaded = gson.fromJson(gson.toJson(record), Record::class.java)
        assertEquals(record, loaded.includeTurns(listOf(first)))
        val appended = loaded.includeTurns(listOf(first, second, second))
        assertEquals(listOf(first, second), appended.turns)
        assertTrue(appended.pinned)
        assertEquals(record.materials, appended.materials)
        assertEquals(record.log.size + 1, appended.log.size)
    }

    @Test fun deletingMaterialRemovesOnlyDependentTurnsDraftsAndChanges() {
        val removed = Mat(id = "M01", kind = "对方回复")
        val kept = Mat(id = "M02", kind = "对方回复")
        val both = SavedTurn(id = "both", sources = mapOf("M01" to 1, "M02" to 1))
        val other = SavedTurn(id = "other", sources = mapOf("M02" to 1))
        val independent = SavedTurn(id = "independent")
        val materials = listOf(removed, kept)
        val record = Record(
            materials = materials,
            turns = listOf(both, other, independent),
            changes = materials.map { Change(it.id, "补付款凭证", 1) },
            drafts = materials.map { Draft(it.id, mapOf(it.id to it.dependency()), "先行协商") }
        )
        val result = gson.fromJson(gson.toJson(record), Record::class.java).drop(removed.id)
        assertEquals(listOf(kept), result.materials)
        assertEquals(listOf(other, independent), result.turns)
        assertEquals(listOf(record.changes.last()), result.changes)
        assertEquals(listOf(record.drafts.last()), result.drafts)
    }
}
