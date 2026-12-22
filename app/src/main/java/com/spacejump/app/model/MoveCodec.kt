// Changed for the private build of SpaceJump (2026-12-22): no screenshot, no image in any
// request, one allowed host. See MODIFICATIONS.md.
package com.spacejump.app.model

import org.json.JSONArray
import org.json.JSONObject

object MoveCodec {

    fun decode(json: String): Move? {
        val o = try {
            JSONObject(json)
        } catch (e: Exception) {
            return null
        }
        val kind = (o.optString("do").ifEmpty { o.optString("action") }).trim().lowercase()
        val sensitive = o.optBoolean("sensitive", false)
        val to = o.optString("to").trim().take(40).ifEmpty { null }
        return when (kind) {
            "tap" -> when {
                o.has("id") -> o.optInt("id", -1).takeIf { it > 0 }?.let { Move.Tap(it, sensitive, to) }
                o.has("x") && o.has("y") -> Move.TapAt(grid(o.optDouble("x")), grid(o.optDouble("y")), sensitive, to)
                else -> null
            }
            "type" -> o.optString("text").takeIf { o.has("text") }
                ?.let { Move.Type(it, o.optBoolean("submit", false), sensitive, to) }
            "scroll" -> when (o.optString("dir").lowercase()) {
                "up" -> Move.Scroll(Dir.UP)
                "down" -> Move.Scroll(Dir.DOWN)
                "left" -> Move.Scroll(Dir.LEFT)
                "right" -> Move.Scroll(Dir.RIGHT)
                else -> null
            }
            "launch", "open" -> o.optString("app").trim().takeIf { it.isNotEmpty() }?.let { Move.Launch(it) }
            "search" -> {
                val app = o.optString("app").trim()
                val q = o.optString("text").ifEmpty { o.optString("query") }.trim()
                if (app.isEmpty() || q.isEmpty()) null else Move.Search(app, q)
            }
            "split" -> o.optString("app").trim().takeIf { it.isNotEmpty() }?.let { Move.Split(it) }
            "back" -> Move.Back
            "home" -> Move.Home
            "recents", "recent" -> Move.Recents
            "pause", "wait" -> Move.Pause(o.optLong("ms", 800L).coerceIn(0L, 5000L))
            "plan", "note" -> o.optString("text").trim().takeIf { it.isNotEmpty() }?.let { Move.Plan(it) }
            "reply", "say" -> o.optString("text").trim().takeIf { it.isNotEmpty() }?.let { Move.Reply(it) }
            "finish", "done" -> Move.Finish(o.optString("note").trim())
            "steps" -> steps(o.optJSONArray("list"))
            "step_done", "next_step" -> Move.StepDone(o.optString("note").trim())
            "your_turn", "handback", "hand_back" -> o.optString("text").trim().takeIf { it.isNotEmpty() }?.let { Move.YourTurn(it.take(200)) }
            "remember" -> remember(o)
            "forget" -> o.optString("said").trim().take(MAX_SAID).takeIf { it.isNotEmpty() }?.let { Move.Forget(it) }
            else -> null
        }
    }

    const val MAX_STEPS = 6
    const val MAX_SAID = 40
    const val MAX_MEANS = 60

    private fun steps(list: JSONArray?): Move? {
        if (list == null) return null
        val items = (0 until list.length()).map { list.optString(it).trim().take(80) }.filter { it.isNotEmpty() }
        return if (items.size < 2) null else Move.Steps(items.take(MAX_STEPS))
    }

    private fun remember(o: JSONObject): Move? {
        val kind = when (o.optString("kind").trim().lowercase()) {
            "person", "contact" -> FactKind.PERSON
            "app" -> FactKind.APP
            "habit", "preference", "pref" -> FactKind.HABIT
            else -> return null
        }
        val said = o.optString("said").trim().take(MAX_SAID)
        val means = o.optString("means").trim().take(MAX_MEANS)
        if (said.isEmpty() || means.isEmpty()) return null
        val app = o.optString("app").trim().take(MAX_SAID).ifEmpty { null }
        return Move.Remember(kind, said, means, app, o.optBoolean("asked", false))
    }

    fun encode(move: Move): String {
        val o = JSONObject()
        when (move) {
            is Move.Tap -> o.put("do", "tap").put("id", move.id)
            is Move.TapAt -> o.put("do", "tap").put("x", move.gx).put("y", move.gy)
            is Move.Type -> {
                o.put("do", "type").put("text", move.text)
                if (move.submit) o.put("submit", true)
            }
            is Move.Scroll -> o.put("do", "scroll").put("dir", move.dir.name.lowercase())
            is Move.Launch -> o.put("do", "launch").put("app", move.app)
            is Move.Search -> o.put("do", "search").put("app", move.app).put("text", move.query)
            is Move.Split -> o.put("do", "split").put("app", move.app)
            Move.Back -> o.put("do", "back")
            Move.Home -> o.put("do", "home")
            Move.Recents -> o.put("do", "recents")
            is Move.Pause -> o.put("do", "pause").put("ms", move.ms)
            is Move.Plan -> o.put("do", "plan").put("text", move.text)
            is Move.Reply -> o.put("do", "reply").put("text", move.text)
            is Move.Finish -> o.put("do", "finish").put("note", move.note)
            is Move.Steps -> o.put("do", "steps").put("list", JSONArray(move.list))
            is Move.StepDone -> o.put("do", "step_done").put("note", move.note)
            is Move.YourTurn -> o.put("do", "your_turn").put("text", move.text)
            is Move.Remember -> {
                o.put("do", "remember").put("kind", move.kind.name.lowercase()).put("said", move.said).put("means", move.means)
                move.app?.let { o.put("app", it) }
                if (move.asked) o.put("asked", true)
            }
            is Move.Forget -> o.put("do", "forget").put("said", move.said)
        }
        if (move.markedSensitive) o.put("sensitive", true)
        move.recipient?.let { o.put("to", it) }
        return o.toString()
    }

    private fun grid(v: Double): Int = if (v.isNaN()) 0 else v.toInt().coerceIn(0, 1000)
}
