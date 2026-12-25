package com.minglu.assistant

import androidx.compose.runtime.*
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

@Composable
fun Workspace.SaveChat(p: Page, r: Record?) {
    val b = conversation
    val title = b.turns.firstOrNull()?.question ?: b.input
    val fallback = title.lineSequence().first().trim().take(22)
    if (r == null) {
        p.Input("name", "事件名称", fallback)
        p.Input("goal", "想解决什么（选填）", lines = 2)
    } else {
        Heading(r.name)
        if (!r.active) { Warn("请先恢复处理。"); return }
    }
    val pending = b.turns.filter { t -> r?.turns?.none { it.id == t.id } != false }
    if (pending.isNotEmpty()) {
        Note("选中后保存整轮对话。AI 回答仅供参考，不会计入事实、付款或办理状态。")
        pending.forEach { t ->
            p.Tick(t.id, t.question, true)
            if (p.flag(t.id, true)) Note(t.answer)
        }
    }
    if (b.input.isNotBlank()) {
        p.Tick("draft", "把输入框的文字另存为本人自述（待核）")
        if (p.flag("draft")) Txt(b.input)
    }
    val add = pending.filter { p.flag(it.id, true) }
    val include = p.flag("draft") && b.input.isNotBlank()
    val name = (p.values["name"] ?: fallback).trim()
    Note("仅存在这台设备的" + (if (session == null) "访客空间" else "当前账号") +
        "。不会自动保存选中的原图或片段。")
    Act(if (r == null) "确认建档" else "确认保存所选对话", enabled = !p.busy &&
            (if (r == null) name.isNotBlank() else add.isNotEmpty() || include)) {
        run(p) {
            val base = r ?: Record(id = p.key, name = name, goal = p["goal"], topic = advise(title + name).topic)
            val statement = if (include) Mat(kind = "本人自述", text = b.input) else null
            fun update(old: Record): Record {
                val next = if (add.isEmpty()) old else old.includeTurns(add)
                return if (statement == null) next else next.add(statement)
            }
            if (r == null) repo.create(update(base)) else repo.commit(p.base ?: r, listOf(p.key), update = ::update)
            if (top === p) {
                val next = ConversationBuffer(base.id)
                next.turns = b.turns.filterNot { t -> add.any { it.id == t.id } }
                next.input = if (include) "" else b.input
                next.selected = b.selected
                next.offline = b.offline
                next.historySize = b.historySize
                next.task = b.task
                next.notice = "已保存到本机。点顶部事件名称查看进展。"
                conversation = next
                root(0)
            }
        }
    }
    Link("取消，不保存") { back() }
}

@Composable
fun Workspace.LocalImport(p: Page) {
    if (session == null) { Note("请登录后再操作。"); return }
    Warn("访客空间包含升级前保存在这台设备的记录。仅在你有权访问这些资料时继续。复制后原记录仍在访客空间，不会发送给服务器。")
    p.Tick("read", "我确认要在此设备查看本机访客事件")
    if (!p.flag("read")) return
    var rows by remember(p) { mutableStateOf<List<Record>?>(null) }
    var failed by remember(p) { mutableStateOf(false) }
    LaunchedEffect(p) {
        try {
            rows = withContext(Dispatchers.IO) {
                val guest = CaseRepository(app)
                try { guest.records.first().filterNot { it.demo } } finally { guest.db.close() }
            }
        } catch (_: Exception) { failed = true }
    }
    val list = rows
    if (list == null) { Note(if (failed) "未能读取原始事件。请保留应用数据。" else "正在读取…"); return }
    if (list.isEmpty()) Note("没有可复制的访客事件。")
    list.forEach { r ->
        Panel(soft, full.testTag("guest-" + r.id)) {
            Txt(r.name, b = true)
            Note("${r.materials.size} 份材料 · ${r.turns.size} 轮对话 · ${r.changed.take(10)}")
            if (allRecords.any { it.id == r.id }) Note("当前账号已有该事件，不会覆盖。")
            else if (p["confirm"] != r.id) Link("选择这件事") { p["confirm"] = r.id }
            else {
                Note("将连同原件、修订、文书和操作记录一起复制到当前账号的加密空间。")
                Act("确认复制", enabled = !p.busy) {
                    run(p) {
                        val ownerRepo = repo
                        withContext(Dispatchers.IO) {
                            val guest = CaseRepository(app)
                            try { ownerRepo.importCopy(guest, r) } finally { guest.db.close() }
                        }
                        if (top === p) {
                            p["confirm"] = ""
                            toast("已复制，原记录保留")
                        }
                    }
                }
                Link("取消") { p["confirm"] = "" }
            }
        }
    }
}
